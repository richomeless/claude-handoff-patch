package app.richomeless.patches.claude.handoff

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.InstructionLocation
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.methodCall
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.string
import app.morphe.patcher.util.addMethod
import app.morphe.patcher.util.registersUsed
import app.richomeless.patches.shared.Constants.COMPATIBILITY_CLAUDE
import com.android.tools.smali.dexlib2.AccessFlags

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
 * Hook (verified by static dex analysis of Claude 1.261224.19, see
 * MENU-HOOK.md in the project notes): the chat menu is built by a Compose
 * composable returning a List of menu entries. It is fingerprinted by its
 * pinned class/name plus the "change project" string, the menu item
 * factory call and the builder finalization call (see ChatMenuFingerprint
 * for why resource-id literals are not used). The new item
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
 * All obfuscated names below are pinned to Claude 1.261224.19. Most are
 * verified to exist before anything is injected; on any other build the
 * patch fails loudly instead of injecting references to missing classes.
 * The three exceptions are documented at PINNED_TYPES below.
 * Fingerprint/API shape follows the Morphe patcher documentation
 * (MorpheApp/morphe-patcher docs: fingerprinting + advanced APIs);
 * the employee-gate pattern was attributed from ahmedyarub/morphe-patches
 * and re-derived on this build. No community patch code was copied.
 */

/** Extension click class the patch turns into a Function0. */
private const val HANDOFF_CLICK =
    "Lapp/richomeless/claudehandoff/extension/HandoffClick;"

/** Obfuscated Kotlin Function0 interface carried by menu items. */
private const val FUNCTION0 = "Lq48/b;"

/**
 * The chat overflow-menu builder composable: Ld51/cq;->H, private final
 * `(Object, Object)Object` in classes4.dex.
 *
 * Deliberately no resource-id literal filters. The previous fingerprint
 * (dev.5/dev.6) matched on the literal cluster 0x7f1414ce ("Untitled"),
 * 0x7f140c0c ("Conversation outline"), "change project", 0x7f140c0d
 * ("Copy conversation ID"), 0x7f140c0e ("Delete") and the finalization
 * call, and failed to match on device (Manager 2.12.0 / Patcher 2.9.1)
 * even though parsing the exact stock base APK proves those instructions
 * occur in Ld51/cq;->H in exactly that order (instruction indexes 35,
 * 512, 576, 680, 740, 756 of 764), with the declared access flags and
 * signature, and that the criteria match exactly one method in the whole
 * base. So something in the on-device patching environment (split merge /
 * resource handling / patcher indexing, cf. the classDefByOrNull misses
 * documented at PINNED_TYPES) does not see the base dex the way static
 * analysis does; the mechanism is unproven.
 *
 * This fingerprint therefore anchors only on things that cannot be
 * renumbered by resource merging: the pinned defining class and method
 * name (this patch only ever targets this one verified build, and the
 * guard below already proves classDefByOrNull finds Ld51/cq;), the plain
 * string "change project" (index 576), the last menu item factory call
 * Le01/d;->BM(...)Lh26/bz; (index 748, the Delete item: destructive flag
 * set, mask 16, unlike the normal items' mask 28), and the builder
 * finalization call Lq32/t;->J(List)Lq33/d; (index 756). Even without
 * definingClass/name, signature + access flags + these three filters in
 * order match exactly one method in the whole base (verified by scan).
 */
private object ChatMenuFingerprint : Fingerprint(
    definingClass = "Ld51/cq;",
    name = "H",
    accessFlags = listOf(AccessFlags.PRIVATE, AccessFlags.FINAL),
    returnType = "Ljava/lang/Object;",
    parameters = listOf("Ljava/lang/Object;", "Ljava/lang/Object;"),
    filters = listOf(
        string("change project"),
        // Last menu item factory call is the Delete item; it anchors the
        // Delete-branch injection point (guard is 17 instructions before
        // it, see execute block).
        methodCall(
            definingClass = "Le01/d;",
            name = "BM",
            parameters = listOf(
                "Ljava/lang/String;",
                "Lh21/d;",
                "Z",
                "Ljava/lang/String;",
                "Lq48/b;",
                "I"
            ),
            returnType = "Lh26/bz;",
            location = InstructionLocation.MatchAfterLast()
        ),
        // Builder finalization: Lq32/t;->J(List)Lq33/d; — its last
        // occurrence anchors the else-branch injection point.
        methodCall(
            definingClass = "Lq32/t;",
            name = "J",
            parameters = listOf("Ljava/util/List;"),
            returnType = "Lq33/d;",
            location = InstructionLocation.MatchAfterLast()
        )
    )
)

/**
 * Pinned obfuscated types the injection references (1.261224.19) that are
 * existence-checked via classDefByOrNull before injecting.
 *
 * Deliberately NOT in this list: FUNCTION0 (Lq48/b;), the menu item type
 * (Lh26/bz;) and the divider singleton type (Lh26/c2;). All three ARE
 * defined in the stock base APK (Lq48/b; and Lh26/bz; in classes2.dex,
 * Lh26/c2; in classes5.dex, verified by parsing class_defs of the exact
 * 1.261224.19 base), and the stock menu code in classes4.dex itself
 * references all three (factory Le01/d;->BM(String,Lh21/d;,Z,String,
 * Lq48/b;,I)Lh26/bz; and field Lh26/c2;->CK:Lh26/c2;), so they resolve
 * at runtime wherever the stock menu works. But on device (Morphe
 * Manager 2.12.0 / Patcher 2.9.1, dev.5) classDefByOrNull returned null
 * for exactly these three while finding every type below, failing the
 * patch on the correct build. The lookup is therefore not a reliable
 * existence test for them; the fingerprint match plus the checks below
 * still pin the build, and the injected smali only references these
 * types the same way the stock menu code already does.
 */
private val PINNED_TYPES = listOf(
    "Ld51/cq;", // menu lambda; field CJ captures the state holder
    "Le01/d;", // menu item factory BM(...)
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
                "Export handoff: pinned Claude 1.261224.19 types not found: $missing"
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

        ChatMenuFingerprint.let { match ->
            val finalize = match.instructionMatches.last()
            // Builder list register (v9 in 1.261224.19), derived from the
            // finalization call instead of hard-coded.
            val builderRegister = finalize.instruction.registersUsed.first()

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
            //  1. right after the Delete guard `if-eqz v33, else`
            //     (instruction 731 in 1.261224.19, 17 instructions before
            //     the Delete item factory call at 748 that the fingerprint
            //     anchors on, and 9 before the Delete label literal at
            //     740), so the item lands above the divider +
            //     Delete that this branch then appends;
            //  2. immediately before finalization (the else branch's
            //     fall-through), appending last when there is no Delete.
            // Explicit registers v0..v6 mirror the stock Delete block:
            // v0 label, v1 icon, v2 destructive, v3 tag, v4 onClick,
            // v5 mask 28 (same as stock normal items), v6 scratch.
            // v6 holds the divider singleton (Lh26/c2;->CK) that the
            // Delete branch appends after insertion point 1, and v4 is
            // reused by the Delete block, so the block restores both
            // (v6 divider, v4 icon catalog from Lh21/d;->F) before
            // returning. No employee
            // flag test and no null-id guard: the click captures the
            // menu state holder (this.CJ, p0 is never overwritten) and
            // resolves the conversation id lazily at tap time. Label is
            // a plain string for now ("Export handoff").
            // instructionMatches[1] is the Delete item factory call
            // (index 748); the Delete guard `if-eqz v33` is 17
            // instructions before it (index 731), verified against the
            // stock instruction stream.
            val deleteFactory = match.instructionMatches[1]
            val deleteGuardIndex = deleteFactory.index - 17
            if (deleteGuardIndex < 0 || deleteGuardIndex >= finalize.index) {
                throw PatchException(
                    "Export handoff: Delete guard not found before Delete item; " +
                        "build differs from Claude 1.261224.19"
                )
            }

            val appendItem = """
                iget-object v6, p0, Ld51/cq;->CJ:Ljava/lang/Object;
                new-instance v4, $HANDOFF_CLICK
                invoke-direct { v4, v6 }, $HANDOFF_CLICK-><init>(Ljava/lang/Object;)V
                const-string v0, "Export handoff"
                sget-object v6, Lh21/d;->F:Lh21/c;
                iget-object v1, v6, Lh21/c;->D6:Lh21/d;
                const/4 v2, 0x0
                const/4 v3, 0x0
                const/16 v5, 0x1c
                invoke-static/range { v0 .. v5 }, Le01/d;->BM(Ljava/lang/String;Lh21/d;ZLjava/lang/String;Lq48/b;I)Lh26/bz;
                move-result-object v0
                sget-object v4, Lh21/d;->F:Lh21/c;
                sget-object v6, Lh26/c2;->CK:Lh26/c2;
                invoke-virtual { v$builderRegister, v0 }, Lq33/d;->add(Ljava/lang/Object;)Z
            """

            // Later index first so the earlier index stays valid.
            match.method.addInstructions(finalize.index, appendItem)
            match.method.addInstructions(deleteGuardIndex + 1, appendItem)
        }
    }
}
