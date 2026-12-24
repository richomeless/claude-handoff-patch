package app.richomeless.patches.claude.handoff

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.InstructionLocation
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.literal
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
 * as Markdown, and opens the share sheet — so a second Claude account can
 * attach the file and continue the work after the first account's quota
 * runs out. No network, no quota use. Claude Code cloud-session export is
 * a separate menu/data path and is not covered yet.
 *
 * Hook (verified by static dex analysis of Claude 1.261222.19, see
 * MENU-HOOK.md in the project notes): the chat menu is built by a Compose
 * composable returning a List of menu entries. It is fingerprinted by the
 * resource-id cluster that co-occurs only there ("Untitled" fallback,
 * "Conversation outline", "Copy conversation ID", "Delete"). The new item
 * is inserted into the same builder list just before finalization, above
 * the divider + Delete entry (appending after Delete put it below the
 * menu fold on device), built through the same item factory as the stock
 * items, and is deliberately NOT gated on the employee/internal flag that
 * hides "Copy conversation ID" from regular users, nor on the
 * conversation id being populated at composition time: the click handler
 * captures the menu state holder and resolves the id lazily at tap time.
 * The injected smali uses explicit dead registers (v0..v6, mirroring the
 * stock Delete block) instead of temporary registers, after the first
 * on-device build (v1.0.0-dev.1, temp registers + append-after-Delete +
 * null-id guard) mounted cleanly but showed no menu item.
 *
 * Click handling: menu items carry an obfuscated Kotlin Function0
 * (`Lq20/b;` in this build). Extension source cannot implement that
 * interface at compile time, so the extension ships a plain
 * `HandoffClick` class and this patch adds the obfuscated interface plus a
 * generated `invoke()` method to it at patch time (extension classes are
 * merged into the app dex and patch-modified extension classes are
 * rewritten by the patcher). `invoke()` calls the extension export entry
 * and returns `kotlin.Unit`.
 *
 * All obfuscated names below are pinned to Claude 1.261222.19 and are
 * verified to exist before anything is injected; on any other build the
 * patch fails loudly instead of injecting references to missing classes.
 * Fingerprint/API shape follows the Morphe patcher documentation
 * (MorpheApp/morphe-patcher docs: fingerprinting + advanced APIs);
 * the employee-gate pattern was attributed from ahmedyarub/morphe-patches
 * and re-derived on this build. No community patch code was copied.
 */

/** Extension click class the patch turns into a Function0. */
private const val HANDOFF_CLICK =
    "Lapp/richomeless/claudehandoff/extension/HandoffClick;"

/** Obfuscated Kotlin Function0 interface carried by menu items. */
private const val FUNCTION0 = "Lq20/b;"

/**
 * The chat overflow-menu builder composable: private final
 * `(Object, Object)Object`, containing the unique resource-id cluster
 * 0x7f1414d5 ("Untitled"), 0x7f140c19 ("Conversation outline"),
 * 0x7f140c1a ("Copy conversation ID"), 0x7f140c1b ("Delete"), the plain
 * string "change project", and ending with the builder finalization call.
 */
private object ChatMenuFingerprint : Fingerprint(
    accessFlags = listOf(AccessFlags.PRIVATE, AccessFlags.FINAL),
    returnType = "Ljava/lang/Object;",
    parameters = listOf("Ljava/lang/Object;", "Ljava/lang/Object;"),
    filters = listOf(
        literal(0x7f1414d5),
        literal(0x7f140c19),
        string("change project"),
        literal(0x7f140c1a),
        literal(0x7f140c1b),
        // Builder finalization: Lq04/v;->J(List)Lq05/d; — inject before
        // its last occurrence so the item lands after Delete.
        methodCall(
            definingClass = "Lq04/v;",
            name = "J",
            parameters = listOf("Ljava/util/List;"),
            returnType = "Lq05/d;",
            location = InstructionLocation.MatchAfterLast()
        )
    )
)

/** Pinned obfuscated types/fields the injection references (1.261222.19). */
private val PINNED_TYPES = listOf(
    FUNCTION0,
    "Ld51/cq;", // menu lambda; field CJ captures the state holder
    "Le11/hh;", // menu item factory B0(...)
    "Lh25/bz;", // menu item type
    "Lh20/d;", // icon type; static field F is the icon catalog
    "Lh20/c;", // icon catalog; field D6 is the copy icon
    "Lq05/d;", // builder list; add(Object)Z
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
                "Export handoff: pinned Claude 1.261222.19 types not found: $missing"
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
            // Builder list register (v9 in 1.261222.19), derived from the
            // finalization call instead of hard-coded.
            val builderRegister = finalize.instruction.registersUsed.first()

            // Insert the item just before finalization, above the trailing
            // divider + Delete (builder index size-2, clamped to 0), so it
            // is visible without scrolling the menu. Explicit registers
            // v0..v6 are dead at this point (live: v8 composer, builder,
            // v37 header list) and mirror the stock Delete block exactly:
            // v0 label, v1 icon, v2 destructive, v3 tag, v4 onClick,
            // v5 mask 28 (same as stock normal items), v6 scratch. No
            // temporary registers, no employee-flag test, and no null-id
            // guard: the click captures the menu state holder (this.CJ,
            // p0 is never overwritten) and resolves the conversation id
            // lazily at tap time, so the item always shows. Label is a
            // plain string for now ("Export handoff"); localize later if
            // North wants Arabic+English.
            match.method.addInstructions(
                finalize.index,
                """
                    iget-object v6, p0, Ld51/cq;->CJ:Ljava/lang/Object;
                    new-instance v4, $HANDOFF_CLICK
                    invoke-direct { v4, v6 }, $HANDOFF_CLICK-><init>(Ljava/lang/Object;)V
                    const-string v0, "Export handoff"
                    sget-object v6, Lh20/d;->F:Lh20/c;
                    iget-object v1, v6, Lh20/c;->D6:Lh20/d;
                    const/4 v2, 0x0
                    const/4 v3, 0x0
                    const/16 v5, 0x1c
                    invoke-static/range { v0 .. v5 }, Le11/hh;->B0(Ljava/lang/String;Lh20/d;ZLjava/lang/Object;Lq20/b;I)Lh25/bz;
                    move-result-object v6
                    invoke-virtual { v$builderRegister }, Lq05/d;->B()I
                    move-result v0
                    add-int/lit8 v0, v0, -0x2
                    if-gez v0, :handoff_insert
                    const/4 v0, 0x0
                    :handoff_insert
                    invoke-virtual { v$builderRegister, v0, v6 }, Lq05/d;->add(ILjava/lang/Object;)V
                """
            )
        }
    }
}
