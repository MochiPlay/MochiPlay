package dev.mochiplay.app.settings

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiConfirmationDialog
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.Text
import dev.mochiplay.app.AppStore
import dev.mochiplay.app.PageId
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.Action
import dev.mochiplay.provider.Reason
import dev.mochiplay.provider.SignInSession
import dev.mochiplay.provider.SignInState
import dev.mochiplay.provider.SourceState
import ui.feice.mochi.list.MochiListLeadingStyle
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

@Composable
private fun plans() = mapOf(
    "trial" to text(Res.string.settings_plan_trial), "individual" to text(Res.string.settings_plan_individual),
    "family" to text(Res.string.settings_plan_family), "student" to text(Res.string.settings_plan_student),
    "none" to text(Res.string.settings_plan_none)
)

@Composable
internal fun planTitle(source: SourceState): String = plans()[source.plan]
    ?: if (source.subscribed) text(Res.string.settings_subscribed) else text(Res.string.settings_plan_none)

@Composable
internal fun AccountIdentity(store: AppStore, onSignIn: () -> Unit) {
    val service = store.provider.account
    if (service == null) {
        MochiListSection(animateHeight = false) {
            MochiListRow(PageId.TERMS.label, value = store.provider.name,
                leading = { Tile("document-text", Color(0xFF258BFF)) }, leadingStyle = MochiListLeadingStyle.Tile,
                chevron = true, onClick = { store.go(PageId.TERMS) })
        }
        return
    }
    val state = store.source
    val signedIn = state.account.isNotBlank()
    val signIn = if (signedIn) Action.SWITCH_ACCOUNT else Action.SIGN_IN
    val others = service.accounts.filterKeys { it != state.account }
    val interactive = service.supportsInteractiveSignIn && store.can(signIn)
    MochiListSection(animateHeight = false) {
        IdentityRow(store, onClick = if (interactive && !signedIn) onSignIn else null)
        MochiListRow(text(Res.string.settings_region), value = state.region)
        if (signedIn && store.can(Action.SOCIAL)) {
            MochiListRow(text(Res.string.settings_profile), chevron = true, onClick = { store.go(PageId.SOCIAL) })
        }
    }
    if (others.isNotEmpty() && store.can(signIn)) {
        val header = if (signedIn) text(Res.string.settings_switch_account) else text(Res.string.settings_choose_account)
        MochiListSection(header = header, animateHeight = false) {
            for ((id, displayName) in others) {
                val action = if (signedIn) text(Res.string.settings_switch_confirm) else text(Res.string.settings_sign_in)
                ConfirmAction(title = displayName, action = action,
                    enabled = !store.transferring) { store.account(signIn, id) }
            }
        }
    }
    if (interactive && signedIn) {
        MochiListSection(animateHeight = false) {
            MochiListRow(
                text(Res.string.settings_sign_in),
                chevron = true,
                onClick = onSignIn,
            )
        }
    }
    if (signedIn && store.can(Action.SIGN_OUT)) {
        MochiListSection(animateHeight = false) {
            ConfirmAction(title = text(Res.string.settings_sign_out), action = text(Res.string.settings_sign_out_confirm),
                destructive = true,
                enabled = !store.transferring) { store.account(Action.SIGN_OUT) }
        }
    }
}

@Composable
internal fun AccountServices(store: AppStore) {
    val service = store.provider.account ?: return
    val state = store.source
    if (state.account.isNotBlank()) {
        val subscription = store.status(Action.SUBSCRIPTION)
        val redeem = store.status(Action.REDEEM)
        if (subscription.visible || redeem.visible) {
            MochiListSection(header = text(Res.string.settings_subscription),
                footer = text(Res.string.settings_subscription_note), animateHeight = false) {
                if (subscription.enabled) {
                    SelectSetting(text(Res.string.settings_plan), state.plan, plans()) { store.account(Action.SUBSCRIPTION, it) }
                } else if (subscription.visible) {
                    MochiListRow(planTitle(state), subtitle = subscription.message)
                }
                if (redeem.enabled) {
                    // Only the synthetic voucher is sent to the demo service. Never ask for a real code.
                    val voucher = "MOCHI-TRIAL"
                    ConfirmAction(text(Res.string.settings_redeem), text(Res.string.settings_redeem_confirm),
                        detail = text(Res.string.settings_voucher, voucher)) {
                        store.account(Action.REDEEM, voucher)
                    }
                } else if (redeem.visible && redeem.message != subscription.message) {
                    MochiListRow(text(Res.string.settings_redeem), subtitle = redeem.message)
                }
            }
        }
        val transfer = store.status(Action.TRANSFER)
        val origins = service.accounts.filterKeys { it != state.account }
        if (transfer.visible && origins.isNotEmpty()) {
            MochiListSection(header = text(Res.string.settings_transfer), animateHeight = false,
                footer = text(Res.string.settings_transfer_note)) {
                when {
                    store.transferring -> MochiListRow(text(Res.string.settings_transferring), loading = true)
                    !transfer.enabled -> MochiListRow(text(Res.string.settings_transfer_unavailable), subtitle = transfer.message)
                    else -> {
                        for ((id, name) in origins) {
                            ConfirmAction(text(Res.string.settings_transfer_from, name), text(Res.string.settings_transfer_confirm)) {
                                store.account(Action.TRANSFER, id)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun InteractiveSignInDialog(store: AppStore, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var session by remember(attempt) { mutableStateOf<SignInSession?>(null) }
    var state by remember(attempt) { mutableStateOf<SignInState>(SignInState.Working()) }
    LaunchedEffect(attempt) {
        val active = try {
            store.provider.account?.signIn()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state = SignInState.Failed(e.message?.takeIf { it.isNotBlank() } ?: text(Res.string.app_failed))
            return@LaunchedEffect
        }
        if (active == null) {
            state = SignInState.Failed(text(Res.string.app_failed))
            return@LaunchedEffect
        }
        session = active
        try {
            val result = active.state.first { next ->
                state = next
                next !is SignInState.Prompt && next !is SignInState.Working
            }
            if (result !is SignInState.Failed) onClose()
        } finally {
            // Leaving the page or cancelling the dialog also releases a pending prompt.
            val last = active.state.value
            if (last is SignInState.Prompt || last is SignInState.Working) {
                withContext(NonCancellable) { active.cancel() }
            }
        }
    }
    val prompt = (state as? SignInState.Prompt)?.prompt
    var showMethods by remember(attempt, prompt) { mutableStateOf(false) }
    val isCode = prompt?.id == "code" || prompt?.id == "sms_code"
    val failed = state as? SignInState.Failed
    val title = text(Res.string.settings_sign_in_title, store.provider.name)
    val label = when (prompt?.id) {
        "email" -> text(Res.string.settings_sign_in_apple_id)
        "password" -> text(Res.string.settings_sign_in_password)
        "code", "sms_code" -> text(Res.string.settings_sign_in_code)
        else -> prompt?.label.orEmpty()
    }
    val message = when {
        showMethods -> text(Res.string.settings_sign_in_method_hint)
        prompt != null -> when (prompt.id) {
            "email" -> text(Res.string.settings_sign_in_email_hint)
            "password" -> text(Res.string.settings_sign_in_password_hint)
            "code" -> text(Res.string.settings_sign_in_code_hint)
            "sms_phone" -> text(Res.string.settings_sign_in_phone_hint)
            "sms_code" -> text(Res.string.settings_sign_in_sms_hint)
            else -> prompt.message
        }
        failed?.reason == Reason.OFFLINE -> text(Res.string.settings_sign_in_network, store.provider.name)
        failed != null -> failed.message.ifBlank { text(Res.string.app_failed) }
        else -> text(Res.string.settings_sign_in_working)
    }
    // MochiDialog calls onDismissRequest after every built-in action. Form buttons
    // must only submit the current step; cancellation belongs to the dialog itself.
    MochiDialog(
        visible = true, onDismissRequest = onClose, title = title, message = message,
        actions = persistentListOf(),
    ) {
        // The editor and both submit paths must capture the same draft for this step.
        key(attempt, prompt) {
            var draft by remember { mutableStateOf("") }
            fun submit(value: String = draft) {
                val active = session ?: return
                if (prompt == null || value.isBlank() || active.state.value != state) return
                draft = ""
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { active.submit(value) }
            }
            if (showMethods && prompt != null) {
                MochiButton({ showMethods = false }, Modifier.fillMaxWidth(), style = MochiButtonStyle.Tonal) {
                    Text(text(Res.string.settings_sign_in_device))
                }
                MochiButton({ prompt.requestSms?.invoke() }, Modifier.fillMaxWidth()) {
                    Text(text(Res.string.settings_sign_in_sms))
                }
            } else if (prompt != null && prompt.choices.isNotEmpty()) {
                prompt.choices.forEachIndexed { index, choice ->
                    MochiButton({ submit(index.toString()) }, Modifier.fillMaxWidth(), style = MochiButtonStyle.Tonal) {
                        Text(choice)
                    }
                }
            } else if (prompt != null) {
                val focus = remember { FocusRequester() }
                val keyboardType = when {
                    prompt.secret -> KeyboardType.Password
                    prompt.id == "email" -> KeyboardType.Email
                    isCode -> KeyboardType.Number
                    else -> KeyboardType.Text
                }
                Text(label)
                MochiTextField(
                    value = draft, onValueChange = { draft = it },
                    // Skip the clickable row around Mochi's editor when requesting keyboard focus.
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).focusProperties { canFocus = false },
                    secure = prompt.secret,
                    keyboardOptions = KeyboardOptions(keyboardType = keyboardType, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
                LaunchedEffect(focus) { focus.requestFocus() }
                if (prompt.requestSms != null) {
                    MochiButton({ showMethods = true }, Modifier.fillMaxWidth(), style = MochiButtonStyle.Text) {
                        Text(text(Res.string.settings_sign_in_more))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MochiButton(onClose, Modifier.weight(1f), style = MochiButtonStyle.Tonal) {
                    Text(text(Res.string.settings_cancel))
                }
                if (failed != null) {
                    MochiButton({ attempt++ }, Modifier.weight(1f)) { Text(text(Res.string.settings_retry)) }
                } else if (prompt != null && !showMethods && prompt.choices.isEmpty()) {
                    MochiButton({ submit() }, Modifier.weight(1f), enabled = draft.isNotBlank()) {
                        Text(text(if (prompt.id == "password") Res.string.settings_sign_in else Res.string.settings_sign_in_continue))
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfirmAction(
    title: String, action: String, detail: String? = null, destructive: Boolean = false,
    enabled: Boolean = true, commit: () -> Unit
) {
    var open by remember(enabled) { mutableStateOf(false) }
    MochiListRow(title, subtitle = detail, destructive = destructive, enabled = enabled,
        onClick = { open = true })
    MochiConfirmationDialog(
        visible = open, onDismissRequest = { open = false }, title = title, message = detail,
        actions = persistentListOf(
            MochiDialogAction(action, if (destructive) MochiDialogActionRole.Destructive else MochiDialogActionRole.Primary,
                enabled = enabled, onClick = commit),
            MochiDialogAction(text(Res.string.settings_cancel), MochiDialogActionRole.Cancel)
        )
    )
}
