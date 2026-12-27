package app.richomeless.patches.claude.handoff

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.util.addMethod
import app.morphe.patcher.util.registersUsed
import app.richomeless.patches.shared.Constants.COMPATIBILITY_CLAUDE
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

/**
 * Adds a one-tap, fully local "Export handoff" item to the overflow menu of
 * a normal Claude conversation. Tapping it reads the conversation from
 * Claude's local snapshot cache (`conversation_snapshots.db`), renders the
 * full chronological log (user/assistant text, step titles + summaries,
 * loaded skills, failures, and every tool Request with its full Response)
 * as Markdown, and saves it straight to Downloads — so a second Claude account can
 * attach the file and continue the work after the first account's quota
 * runs out. No network, no quota use. Claude Code cloud-session export is
 * a separate menu/data path and is not covered yet.
 *
 * Hook (verified by static dex analysis of Claude 1.261225.19, see
 * MENU-HOOK.md in the project notes): the chat menu is built by a Compose
 * composable returning a List of menu entries. It is resolved directly
 * from its pinned class by name/signature and its instructions are
 * scanned for anchors (see MENU_BUILDER_CLASS below for why the
 * fingerprint matcher is not used). The new item
 * is appended to the same builder list in both arms of the Delete branch
 * (see the execute block: a single insertion before finalization was
 * jumped over by the Delete branch's goto in dev.1/dev.2, proven by
 * diffing the on-device patched APK), landing above the divider + Delete
 * entry, built through the same item factory as the stock items, and is
 * deliberately NOT gated on the employee/internal flag that hides "Copy
 * conversation ID" from regular users, nor on the conversation id being
 * populated at composition time: the click handler captures the menu
 * state holder and resolves the id lazily at tap time. The injected
 * smali uses explicit registers (v0..v6, mirroring the stock Delete
 * block) instead of temporary registers.
 *
 * Click handling: menu items carry an obfuscated Kotlin Function0
 * (`Lq48/b;` in this build). Extension source cannot implement that
 * interface at compile time, so the extension ships a plain
 * `HandoffClick` class and this patch adds the obfuscated interface plus a
 * generated `invoke()` method to it at patch time (extension classes are
 * merged into the app dex and patch-modified extension classes are
 * rewritten by the patcher). `invoke()` calls the extension export entry
 * and returns `kotlin.Unit`.
 *
 * All obfuscated names below are pinned to Claude 1.261225.19. Most are
 * verified to exist before anything is injected; on any other build the
 * patch fails loudly instead of injecting references to missing classes.
 * The three exceptions are documented at PINNED_TYPES below.
 * Patcher API shape follows the Morphe patcher documentation
 * (MorpheApp/morphe-patcher docs: advanced APIs) and local patch code;
 * the employee-gate pattern was attributed from ahmedyarub/morphe-patches
 * and re-derived on this build. No community patch code was copied.
 */

/** Extension click class the patch turns into a Function0. */
private const val HANDOFF_CLICK =
    "Lapp/richomeless/claudehandoff/extension/HandoffClick;"

/** Obfuscated Kotlin Function0 interface carried by menu items. */
private const val FUNCTION0 = "Lq48/b;"

/**
 * The chat overflow-menu builder composable: Ld60/bx0;->B, private final
 * `(Object, Object)Object` in classes5.dex (785 instructions, 44
 * registers), resolved directly instead of through the fingerprint
 * matcher.
 *
 * Why no fingerprint: device tests on Claude 1.261224.19 (Manager
 * 2.12.0 / Patcher 2.9.1) proved Morphe Manager can patch a cached
 * copy of the previous Claude build while reporting the installed
 * version: dev.5-dev.7 guard/fingerprint failures and dev.8's
 * diagnostics (Ld51/cq;->H with 28 instructions, the 1.261222.19
 * shape, instead of that build's 764-instruction builder) were all
 * stale input, not patcher indexing. Clearing the Manager cache and
 * re-selecting the installed app made dev.8 patch and work on
 * 1.261224.19. Direct resolution plus instruction anchors keeps that
 * failure mode diagnosable: the builder is taken from its pinned
 * class def by name + signature and scanned for string
 * "change project" (index 597), last menu item factory call
 * Le02/p;->BQ(...)Lh26/bx; (index 769, the Delete item: destructive
 * flag set, mask 16, unlike the normal items' mask 28), and builder
 * finalization Lq32/t;->J(List)Lq33/d; (index 777). In the previous
 * build Ld60/bx0; is an unrelated lambda class with no B method, so
 * a cached 1.261224.19 (or older) input fails resolution/anchors and
 * the error says to clear the Manager cache and re-select the
 * installed app, instead of injecting 1.261225.19 references into a
 * previous build's body (which could never root-mount over the
 * installed app anyway). Every failure carries diagnostics
 * (candidate methods, full method table of the builder class,
 * instruction count, anchor indexes, pinned-type presence).
 */
private const val MENU_BUILDER_CLASS = "Ld60/bx0;"
private const val MENU_BUILDER_NAME = "B"
private const val MENU_FACTORY_CLASS = "Le02/p;"
private const val MENU_FACTORY_NAME = "BQ"
private const val MENU_FINALIZE_CLASS = "Lq32/t;"
private const val MENU_FINALIZE_NAME = "J"

/** Indexes of instructions whose method reference matches class + name. */
private fun methodCallIndexes(
    instructions: List<Instruction>,
    definingClass: String,
    name: String
): List<Int> = instructions.indices.filter { index ->
    val reference = (instructions[index] as? ReferenceInstruction)?.reference
        as? MethodReference
    reference != null &&
        reference.definingClass == definingClass &&
        reference.name == name
}

/** Indexes of exact-signature factory/finalization calls, for diagnostics. */
private fun exactCallIndexes(
    instructions: List<Instruction>,
    definingClass: String,
    name: String,
    parameters: List<String>,
    returnType: String
): List<Int> = methodCallIndexes(instructions, definingClass, name).filter { index ->
    val reference = (instructions[index] as ReferenceInstruction).reference
        as MethodReference
    reference.parameterTypes.map { it.toString() } == parameters &&
        reference.returnType == returnType
}

/**
 * Pinned obfuscated types the injection references (1.261225.19) that are
 * existence-checked via classDefByOrNull before injecting.
 *
 * Deliberately NOT in this list: FUNCTION0 (Lq48/b;), the menu item type
 * (Lh26/bx;) and the divider singleton type (Lh26/c1;). All three ARE
 * defined in the stock base APK (Lq48/b; and Lh26/bx; in classes2.dex,
 * Lh26/c1; in classes5.dex, verified by parsing class_defs of the exact
 * 1.261225.19 base), and the stock menu code in classes5.dex itself
 * references all three (factory Le02/p;->BQ(String,Lh21/d;,Z,String,
 * Lq48/b;,I)Lh26/bx; and field Lh26/c1;->CK:Lh26/c1;), so they resolve
 * at runtime wherever the stock menu works. They stay out of this guard
 * so stale cached input (a previous Claude build, where these names
 * exist as unrelated classes) reaches the explicit stale-input
 * diagnostic below instead of a bare "types not found"; the direct
 * builder resolution plus the checks below still pin the build, and the
 * injected smali only references these types the same way the stock
 * menu code already does.
 */
private val PINNED_TYPES = listOf(
    "Ld60/bx0;", // menu lambda; field CK captures the state holder
    "Le02/p;", // menu item factory BQ(...)
    "Lh21/d;", // icon type; static field F is the icon catalog
    "Lh21/c;", // icon catalog; field D6 is the copy icon
    "Lq33/d;", // builder list; add(Object)Z
    "Lkotlin/Unit;"
)

@Suppress("unused")
val exportHandoffPatch = bytecodePatch(
    name = "Export handoff",
    description = "Adds an Export handoff item to the conversation menu that saves the " +
        "full conversation log (including tool requests and responses) as a Markdown " +
        "file, locally, so another Claude account can continue the work.",
    default = true
) {
    compatibleWith(COMPATIBILITY_CLAUDE)

    extendWith("extensions/handoff.mpe")

    execute {
        // Fail loudly on a build whose obfuscation differs, instead of
        // injecting references to classes that do not exist.
        val missing = PINNED_TYPES.filter { classDefByOrNull(it) == null }
        if (missing.isNotEmpty()) {
            throw PatchException(
                "Export handoff: pinned Claude 1.261225.19 types not found: $missing. " +
                    "If Morphe is patching a cached previous Claude build, " +
                    "clear Morphe Manager's cache, re-select the installed " +
                    "app, and patch again."
            )
        }

        // Turn the extension click class into the menu's Function0:
        // add the obfuscated interface and a generated invoke() that runs
        // the export and returns kotlin.Unit.
        mutableClassDefBy(HANDOFF_CLICK).apply {
            if (FUNCTION0 !in interfaces) {
                interfaces.add(FUNCTION0)
            }
            if (methods.none { it.name == "invoke" && it.parameters.isEmpty() }) {
                addMethod(
                    name = "invoke",
                    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.FINAL),
                    returnType = "Ljava/lang/Object;",
                    smali = """
                        invoke-virtual { p0 }, $HANDOFF_CLICK->export()V
                        sget-object v0, Lkotlin/Unit;->B:Lkotlin/Unit;
                        return-object v0
                    """
                )
            }
        }

        // Resolve the menu builder directly from its pinned class def
        // (see MENU_BUILDER_CLASS for why the fingerprint matcher is not
        // used). Every failure below throws with diagnostics North can
        // paste back: candidate methods, instruction count, anchor
        // indexes, and pinned-type presence in the patcher index.
        fun diagnostics(detail: String): String {
            val presence = (PINNED_TYPES + listOf(FUNCTION0, "Lh26/bx;", "Lh26/c1;"))
                .joinToString(", ") { "$it=${classDefByOrNull(it) != null}" }
            return "Export handoff: $detail [pinned presence: $presence]"
        }

        val menuClass = mutableClassDefBy(MENU_BUILDER_CLASS)

        // Full method table of the menu class as the patcher sees it,
        // with per-method anchor counts. Included in every failure
        // below so the error shows the actual input build's shape
        // (dev.8 proved the patcher can be fed a cached previous
        // Claude build: see MENU_BUILDER_CLASS).
        fun methodTable(): String = menuClass.methods.joinToString(", ") { method ->
            val methodInstructions =
                method.implementation?.instructions?.toList().orEmpty()
            val methodStringIndex = methodInstructions.indexOfFirst { instruction ->
                ((instruction as? ReferenceInstruction)?.reference
                    as? StringReference)?.string == "change project"
            }
            val methodFactoryCount = methodCallIndexes(
                methodInstructions, MENU_FACTORY_CLASS, MENU_FACTORY_NAME
            ).size
            val methodFinalizeCount = methodCallIndexes(
                methodInstructions, MENU_FINALIZE_CLASS, MENU_FINALIZE_NAME
            ).size
            "${method.name}(${method.parameterTypes.joinToString("") { it.toString() }})" +
                "${method.returnType} flags=0x${Integer.toHexString(method.accessFlags)} " +
                "insns=${methodInstructions.size} string@$methodStringIndex " +
                "factory=$methodFactoryCount finalize=$methodFinalizeCount"
        }
        val signatureCandidates = menuClass.methods.filter { method ->
            method.returnType == "Ljava/lang/Object;" &&
                method.parameterTypes.map { it.toString() } ==
                listOf("Ljava/lang/Object;", "Ljava/lang/Object;")
        }
        val candidates = signatureCandidates.filter { it.name == MENU_BUILDER_NAME }
        if (candidates.size != 1) {
            val described = signatureCandidates.joinToString(", ") { method ->
                "${method.name} flags=0x${Integer.toHexString(method.accessFlags)}"
            }
            // In Claude 1.261224.19 Ld60/bx0; is an unrelated lambda
            // class with no B method, so a missing/ambiguous B is the
            // stale-cached-input signature (see MENU_BUILDER_CLASS).
            val staleNote = if (candidates.isEmpty()) {
                "Morphe appears to be patching a cached copy of a " +
                    "previous Claude build (1.261224.19 or older), not " +
                    "the installed 1.261225.19. Clear Morphe Manager's " +
                    "cache, remove Claude from Manager and re-select " +
                    "the installed app, then patch again. "
            } else {
                ""
            }
            throw PatchException(
                diagnostics(
                    staleNote +
                        "expected exactly one $MENU_BUILDER_CLASS->$MENU_BUILDER_NAME" +
                        "(Object,Object)Object, found ${candidates.size}; " +
                        "(Object,Object)Object methods in class: [$described]; " +
                        "all methods in class: [${methodTable()}]"
                )
            )
        }
        val menuMethod = candidates.single()
        val instructions = menuMethod.implementation?.instructions?.toList()
            ?: throw PatchException(
                diagnostics(
                    "$MENU_BUILDER_CLASS->$MENU_BUILDER_NAME has no implementation; " +
                        "flags=0x${Integer.toHexString(menuMethod.accessFlags)}"
                )
            )

        // Anchors, in stock order: "change project" string (597), last
        // factory call BQ (769, the Delete item), last finalization
        // call J (777). Exact-signature indexes are recorded for
        // diagnostics; the anchors themselves match on class + name so
        // a reference-signature indexing quirk cannot fail the patch
        // the way the fingerprint filters did.
        val stringIndex = instructions.indexOfFirst { instruction ->
            ((instruction as? ReferenceInstruction)?.reference as? StringReference)
                ?.string == "change project"
        }
        val factoryIndexes = methodCallIndexes(
            instructions, MENU_FACTORY_CLASS, MENU_FACTORY_NAME
        )
        val finalizeIndexes = methodCallIndexes(
            instructions, MENU_FINALIZE_CLASS, MENU_FINALIZE_NAME
        )
        val exactFactoryIndexes = exactCallIndexes(
            instructions, MENU_FACTORY_CLASS, MENU_FACTORY_NAME,
            listOf(
                "Ljava/lang/String;", "Lh21/d;", "Z",
                "Ljava/lang/String;", FUNCTION0, "I"
            ),
            "Lh26/bx;"
        )
        val exactFinalizeIndexes = exactCallIndexes(
            instructions, MENU_FINALIZE_CLASS, MENU_FINALIZE_NAME,
            listOf("Ljava/util/List;"), "Lq33/d;"
        )
        val deleteFactoryIndex = factoryIndexes.lastOrNull() ?: -1
        val finalizeIndex = finalizeIndexes.lastOrNull() ?: -1
        // Delete guard `if-eqz v34` is 17 instructions before the
        // Delete item factory call (752 vs 769), verified against the
        // stock instruction stream.
        val deleteGuardIndex = deleteFactoryIndex - 17
        val anchorsValid = stringIndex >= 0 &&
            deleteFactoryIndex > stringIndex &&
            finalizeIndex > deleteFactoryIndex &&
            deleteGuardIndex > stringIndex &&
            instructions[deleteGuardIndex].opcode == Opcode.IF_EQZ
        if (!anchorsValid) {
            // Stale-input signature: B exists but is not the
            // 785-instruction builder of 1.261225.19, so the patcher
            // was fed a different (cached previous) build. Say so
            // plainly with the remedy; injecting this build's
            // references into another body could never root-mount
            // over the installed app.
            val staleNote = if (instructions.size != 785) {
                "Morphe appears to be patching a cached copy of a " +
                    "previous Claude build (1.261224.19 or older), not " +
                    "the installed 1.261225.19. Clear Morphe Manager's " +
                    "cache, remove Claude from Manager and re-select " +
                    "the installed app, then patch again. "
            } else {
                ""
            }
            throw PatchException(
                diagnostics(
                    staleNote +
                        "menu builder anchors not found in expected shape; " +
                        "method=$MENU_BUILDER_CLASS->$MENU_BUILDER_NAME " +
                        "flags=0x${Integer.toHexString(menuMethod.accessFlags)} " +
                        "instructions=${instructions.size} " +
                        "stringIndex=$stringIndex " +
                        "factoryIndexes=$factoryIndexes " +
                        "exactFactoryIndexes=$exactFactoryIndexes " +
                        "finalizeIndexes=$finalizeIndexes " +
                        "exactFinalizeIndexes=$exactFinalizeIndexes " +
                        "deleteGuardIndex=$deleteGuardIndex " +
                        "guardOpcode=" +
                        (instructions.getOrNull(deleteGuardIndex)?.opcode
                            ?.toString() ?: "none") +
                        "; all methods in class: [${methodTable()}]"
                )
            )
        }

        // Builder list register (v9 in 1.261225.19), derived from the
        // finalization call instead of hard-coded.
        val builderRegister = instructions[finalizeIndex].registersUsed.first()

        // Root cause of the missing item in v1.0.0-dev.1/dev.2,
        // proven by diffing the on-device patched APK against stock:
        // the injection sat immediately before builder finalization,
        // but the Delete branch ends with `goto finalization`, and
        // the patcher retargets that goto to the finalization
        // instruction itself — jumping straight over the injected
        // block. Whenever Delete is present (the normal case) the
        // item was never added; only the no-Delete fall-through path
        // executed it. Inserting before the Delete guard does not
        // help either: every path reaches that guard via a goto,
        // which would likewise skip an insertion placed there.
        //
        // Fix: insert the same append block into BOTH branches, at
        // points reached by fall-through, so exactly one copy runs:
        //  1. right after the Delete guard `if-eqz v34, else`
        //     (instruction 752 in 1.261225.19, 17 instructions before
        //     the Delete item factory call at 769, and 9 before the
        //     Delete label literal at 761), so the item lands above
        //     the divider + Delete that this branch then appends;
        //  2. immediately before finalization (the else branch's
        //     fall-through), appending last when there is no Delete.
        // Explicit registers v0..v6 mirror the stock Delete block:
        // v0 label, v1 icon, v2 destructive, v3 tag, v4 onClick,
        // v5 mask 28 (same as stock normal items), v6 scratch.
        // v6 holds the divider singleton (Lh26/c1;->CK) that the
        // Delete branch appends after insertion point 1, and v4 is
        // reused by the Delete block, so the block restores both
        // (v6 divider, v4 icon catalog from Lh21/d;->F) before
        // returning. No employee
        // flag test and no null-id guard: the click captures the
        // menu state holder (this.CK, the Lg14/c; whose B.B is the
        // conversation id; p0 is never overwritten) and
        // resolves the conversation id lazily at tap time. Label is
        // a plain string for now ("Export handoff").
        val appendItem = """
            iget-object v6, p0, Ld60/bx0;->CK:Ljava/lang/Object;
            new-instance v4, $HANDOFF_CLICK
            invoke-direct { v4, v6 }, $HANDOFF_CLICK-><init>(Ljava/lang/Object;)V
            const-string v0, "Export handoff"
            sget-object v6, Lh21/d;->F:Lh21/c;
            iget-object v1, v6, Lh21/c;->D6:Lh21/d;
            const/4 v2, 0x0
            const/4 v3, 0x0
            const/16 v5, 0x1c
            invoke-static/range { v0 .. v5 }, Le02/p;->BQ(Ljava/lang/String;Lh21/d;ZLjava/lang/String;Lq48/b;I)Lh26/bx;
            move-result-object v0
            sget-object v4, Lh21/d;->F:Lh21/c;
            sget-object v6, Lh26/c1;->CK:Lh26/c1;
            invoke-virtual { v$builderRegister, v0 }, Lq33/d;->add(Ljava/lang/Object;)Z
        """

        // Later index first so the earlier index stays valid.
        menuMethod.addInstructions(finalizeIndex, appendItem)
        menuMethod.addInstructions(deleteGuardIndex + 1, appendItem)
    }
}
