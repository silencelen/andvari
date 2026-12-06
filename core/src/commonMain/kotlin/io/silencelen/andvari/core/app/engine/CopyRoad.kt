package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.KeepOffCheck
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.content.CaughtLoginsGo
import io.silencelen.andvari.core.client.items.CopyDeletion

/**
 * The road by which this device's copy of an account at rest is to be deleted, as the one deletion of a copy at rest
 * takes it ([EngineAppApi.deleteCopyAtRest]). A copy whose mark says that it stopped at a jump of the server's change
 * counter goes only by its person (no copy goes without its person): the sign-out after
 * its question about the backup file was answered, "Keep me signed in" turned off after its question was answered, the
 * person's forgetting of the server, and (so that no stopped copy is left at rest with
 * nothing on the device that leads to it) the forgetting after a deletion whose outcome is not known, the forgetting of
 * an earlier account, and the deletion of the account its server confirmed; and the removal of an account a phone holds
 * as its server's operator, whose confirmation says that this phone's copy is deleted. Each is a [StopEnd], made only from the
 * object the person answered or confirmed. Every other road is [Other], which the deletion refuses for a stopped copy.
 */
internal sealed class CopyRoad(
    /** Why the copy goes, for what goes with it (its kept records, the save queue); null where only the file goes. */
    val why: CopyDeletion?,
    /** Which of the logins the phone caught go with it ([ContentStores.drop]); null: none, and their key stays. */
    val caught: CaughtLoginsGo?,
) {
    /**
     * Any road that is not one of a stop's own ends: the logins caught for the account that goes go, unless [caught] says
     * otherwise; another account's stay, sealed, for its own next sign-in.
     */
    class Other(why: CopyDeletion?, caught: CaughtLoginsGo = CaughtLoginsGo.THE_ACCOUNTS) : CopyRoad(why, caught)

    /** One of a stop's own ends. */
    class StopEnd private constructor(why: CopyDeletion?, caught: CaughtLoginsGo?) : CopyRoad(why, caught) {
        companion object {
            /**
             * The sign-out of [confirmed], the check the person confirmed: a stop's end only where that check asked the
             * question about the backup file ([SignOutCheck.restoredStop]); otherwise a sign-out like any other. The
             * logins the phone caught beside the stopped copy stay for the account's next sign-in. Any other sign-out takes
             * the account's own caught logins, and no other account's.
             */
            fun afterSignOutQuestion(confirmed: SignOutCheck): CopyRoad =
                if (confirmed.restoredStop) StopEnd(CopyDeletion.SIGNED_OUT, CaughtLoginsGo.NONE) else Other(CopyDeletion.SIGNED_OUT)

            /**
             * "Keep me signed in" turned off after the person answered [confirmed]: the file goes, and the account's kept
             * records with it as at a sign-out. The person stays signed in: the logins the
             * phone caught and their key stay.
             */
            fun afterKeepOffQuestion(@Suppress("UNUSED_PARAMETER") confirmed: KeepOffCheck): CopyRoad = StopEnd(CopyDeletion.SIGNED_OUT, null)

            /**
             * "Forget this server", confirmed for [confirmed], the server on show: the logins caught for every account of that
             * server go, and only those.
             */
            fun forgettingTheServer(@Suppress("UNUSED_PARAMETER") confirmed: InstanceSnapshot): CopyRoad =
                StopEnd(CopyDeletion.FORGOT_SERVER, CaughtLoginsGo.THE_SERVERS)

            /**
             * "Forget the server at the new address" for [confirmed], the card on show, once its check allowed it: the
             * person's yes where the check asked, or a check that asked nothing. What goes is as in the other forgetting.
             */
            fun forgettingTheServer(@Suppress("UNUSED_PARAMETER") confirmed: InstanceCardState.Moved): CopyRoad =
                StopEnd(CopyDeletion.FORGOT_SERVER, CaughtLoginsGo.THE_SERVERS)

            /**
             * The forgetting after a deletion whose outcome is not known, of [confirmed], the check the person confirmed: a
             * stop's end only where that check asked the question about the backup file ([ForgetUnknownDeletion.restoredStop]).
             * The logins caught beside the copy stay: the account may still be there, and its next sign-in takes them.
             */
            fun afterForgetQuestion(confirmed: ForgetUnknownDeletion): CopyRoad =
                if (confirmed.restoredStop) StopEnd(CopyDeletion.FORGOT_SERVER, CaughtLoginsGo.NONE) else Other(CopyDeletion.FORGOT_SERVER)

            /**
             * "Forget the earlier account on this device", of [confirmed], the confirmation the person took: a stop's end only
             * where that confirmation said that the stopped copy goes ([EarlierAccountKnown.restoredStop]). Either way the
             * logins caught for that account go, and only those.
             */
            fun forgettingTheEarlierAccount(confirmed: EarlierAccountKnown): CopyRoad =
                if (confirmed.restoredStop) StopEnd(CopyDeletion.FORGOT_SERVER, CaughtLoginsGo.THE_ACCOUNTS)
                else Other(CopyDeletion.FORGOT_SERVER, CaughtLoginsGo.THE_ACCOUNTS)

            /**
             * The deletion of the account that its server confirmed, of [confirmed], the mark of the deletion the person
             * confirmed (kept at rest, so a deletion a stop cut is finished by the same end). It asks nothing about a backup
             * file and cannot: a copy stopped after the deletion's question came after it (the deletion is not offered on a
             * stopped copy), and the account's keys are forgotten with the deletion, so the copy could never be opened again
             * on this device. The logins caught for that account go, and only those.
             */
            fun afterConfirmedDeletion(@Suppress("UNUSED_PARAMETER") confirmed: EngineAccountSettings.Companion.DeletionMark): CopyRoad =
                StopEnd(CopyDeletion.ACCOUNT_DELETED, CaughtLoginsGo.THE_ACCOUNTS)

            /**
             * The removal of the account a phone holds as its server's operator, of [confirmed], the card on show whose
             * confirmation says that the removal deletes this phone's copy
             * ([io.silencelen.andvari.core.app.HeldOperatorAccount.removeLine]): a stopped copy goes with it, so that none
             * is left at rest with nothing on the device that leads to it. What else goes is what a sign-out takes, as the
             * removal of a copy that is not stopped takes it: of the logins the phone caught, that account's own.
             */
            fun removingTheHeldAccount(@Suppress("UNUSED_PARAMETER") confirmed: io.silencelen.andvari.core.app.HeldOperatorAccount): CopyRoad =
                StopEnd(CopyDeletion.SIGNED_OUT, CaughtLoginsGo.THE_ACCOUNTS)
        }
    }
}
