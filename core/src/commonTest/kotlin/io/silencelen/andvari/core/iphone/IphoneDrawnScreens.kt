package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.EntryScreen
import kotlin.reflect.KClass

/**
 * The exact row ids of each entry screen whose list the tests pin whole, written out as plain text so that a change to a
 * screen's rows shows here once. A test that checks its own screen's rows more closely replaces that screen's entry.
 */
internal val drawnEntryIds: Map<KClass<*>, List<String>> = mapOf(
    EntryScreen.SignInChoice::class to listOf("signInChoice.title", "signInChoice.link", "signInChoice.password", "signInChoice.forgot", "signInChoice.gap", "signInChoice.back"),
    EntryScreen.Forgot::class to listOf("forgot.title", "forgot.kit", "forgot.operator", "forgot.gap", "forgot.back"),
    EntryScreen.LinkRequired::class to listOf("linkRequired.title", "linkRequired.body", "linkRequired.gap", "linkRequired.link", "linkRequired.cancel"),
    EntryScreen.OwnServer::class to listOf("ownServer.title", "ownServer.address", "ownServer.connect", "ownServer.gap", "ownServer.back"),
    EntryScreen.LinkDeviceEntry::class to listOf("linkEntry.title", "linkEntry.scan", "linkEntry.field", "linkEntry.continue", "linkEntry.gap", "linkEntry.back"),
)

/** The prefix every row id of each drawn entry screen starts with, for the screens whose ids are not pinned whole. */
internal val drawnEntryPrefixes: Map<KClass<*>, String> = mapOf(
    EntryScreen.FirstRun::class to "firstRun.",
    EntryScreen.SignInServer::class to "signInServer.",
    EntryScreen.OwnServer::class to "ownServer.",
    EntryScreen.SignIn::class to "signIn.",
    EntryScreen.CheckAccount::class to "checkAccount.",
    EntryScreen.TrustGate::class to "trustGate.",
    EntryScreen.Server::class to "server.",
    // This screen is drawn for some of its states only, so the other screens' tests hold nothing about its ids, and its own test holds them.
    EntryScreen.ServerChanged::class to "",
    EntryScreen.AddressMismatch::class to "addressMismatch.",
    EntryScreen.JoinInvite::class to "joinInvite.",
    EntryScreen.SignUpEmail::class to "signUpEmail.",
    EntryScreen.SignUpCode::class to "signUpCode.",
    EntryScreen.CreateAccount::class to "createAccount.",
    EntryScreen.NotTakingAccounts::class to "notTaking.",
    EntryScreen.LinkDeviceWaiting::class to "linkWaiting.",
    EntryScreen.LinkDeviceEntry::class to "linkEntry.",
    EntryScreen.LinkDeviceCode::class to "linkCode.",
    EntryScreen.InviteEntry::class to "inviteEntry.",
    EntryScreen.KitEntry::class to "kitEntry.",
    EntryScreen.KitRecover::class to "kitRecover.",
    EntryScreen.ReplacePassword::class to "replacePassword.",
    EntryScreen.AskOperator::class to "askOperator.",
    EntryScreen.LinkDeviceEnded::class to "linkEnded.",
    EntryScreen.LinkDevicePassword::class to "linkPassword.",
    EntryScreen.RecoveryWarning::class to "recoveryWarning.",
    EntryScreen.OperatorHelp::class to "operatorHelp.",
)
