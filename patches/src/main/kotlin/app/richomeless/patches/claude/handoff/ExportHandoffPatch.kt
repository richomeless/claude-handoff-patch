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
 * is appended to the same builder list just before finalization, built
 * through the same item factory as the stock items, and is deliberately
 * NOT gated on the employee/internal flag that hides
 * "Copy conversation ID" from regular users.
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
    "Lg13/d;", // state holder; field B is the conversation id wrapper
    "Lf01/tn;", // id wrapper; field B is the id String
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

            // Append the item just before finalization. Temporary registers
            // t0..t5 are the factory arguments (label, icon, destructive,
            // tag, onClick, mask 28 — the same mask as stock normal items),
            // t6 is scratch. The conversation id is re-derived from `this`
            // (p0, never overwritten): this.CJ -> Lg13/d;->B -> Lf01/tn;->B.
            // No employee-flag test: the item shows for every user.
            // Label is a plain string for now ("Export handoff"); localize
            // later if North wants Arabic+English.
            match.method.addInstructions(
                finalize.index,
                """
                    iget-object t6, p0, Ld51/cq;->CJ:Ljava/lang/Object;
                    check-cast t6, Lg13/d;
                    iget-object t6, t6, Lg13/d;->B:Lf01/tn;
                    iget-object t6, t6, Lf01/tn;->B:Ljava/lang/String;
                    if-eqz t6, :handoff_skip
                    new-instance t4, $HANDOFF_CLICK
                    invoke-direct { t4, t6 }, $HANDOFF_CLICK-><init>(Ljava/lang/String;)V
                    const-string t0, "Export handoff"
                    sget-object t6, Lh20/d;->F:Lh20/c;
                    iget-object t1, t6, Lh20/c;->D6:Lh20/d;
                    const/4 t2, 0x0
                    const/4 t3, 0x0
                    const/16 t5, 0x1c
                    invoke-static/range { t0 .. t5 }, Le11/hh;->B0(Ljava/lang/String;Lh20/d;ZLjava/lang/Object;Lq20/b;I)Lh25/bz;
                    move-result-object t6
                    invoke-virtual { v$builderRegister, t6 }, Lq05/d;->add(Ljava/lang/Object;)Z
                    :handoff_skip
                    nop
                """
            )
        }
    }
}
