package com.thiago.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.thiago.ledger.domain.Account;
import com.thiago.ledger.domain.AccountEvent;
import com.thiago.ledger.domain.Rejection;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Given these events, when this command, then that event or a rejection. No database. */
class AccountTest {

    private final UUID id = UUID.randomUUID();

    private Account given(AccountEvent... events) {
        return Account.empty(id).replay(List.of(events));
    }

    private Account funded(long balance, long overdraft) {
        return given(new AccountEvent.Opened("Ana", overdraft), new AccountEvent.Deposited(balance));
    }

    @Test
    void stateIsTheFoldOfItsEvents() {
        Account account = given(new AccountEvent.Opened("Ana", 0), new AccountEvent.Deposited(1000),
                new AccountEvent.Withdrawn(300), new AccountEvent.TransferReceived(UUID.randomUUID(), id, 50),
                new AccountEvent.TransferSent(UUID.randomUUID(), id, 100));

        assertThat(account.balance()).isEqualTo(650);
        assertThat(account.version()).isEqualTo(5);
    }

    @Test
    void withdrawalMayUseTheOverdraftButNotExceedIt() {
        Account account = funded(100, 50);

        assertThat(account.withdraw(150)).isEqualTo(new AccountEvent.Withdrawn(150));
        rejects(() -> account.withdraw(151), Rejection.Reason.NOT_ALLOWED);
    }

    @Test
    void decidingDoesNotChangeTheState() {
        Account account = funded(100, 0);
        account.withdraw(40);
        assertThat(account.balance()).isEqualTo(100);
    }

    @Test
    void opensOnlyOnceAndWithValidData() {
        rejects(() -> funded(1, 0).open("Ana", 0), Rejection.Reason.ALREADY_EXISTS);
        rejects(() -> Account.empty(id).open(" ", 0), Rejection.Reason.INVALID);
        rejects(() -> Account.empty(id).open(null, 0), Rejection.Reason.INVALID);
        rejects(() -> Account.empty(id).open("Ana", -1), Rejection.Reason.INVALID);
    }

    @Test
    void rejectsBadAmountsAndUnknownAccounts() {
        rejects(() -> funded(1, 0).deposit(0), Rejection.Reason.INVALID);
        rejects(() -> funded(1, 0).deposit(Account.MAX_AMOUNT + 1), Rejection.Reason.INVALID);
        rejects(() -> Account.empty(id).deposit(1), Rejection.Reason.NOT_FOUND);
        rejects(() -> funded(1, 0).send(UUID.randomUUID(), id, 1), Rejection.Reason.INVALID);
    }

    @Test
    void closesOnlyWithZeroBalanceAndThenRefusesEverything() {
        rejects(() -> funded(1, 0).close(), Rejection.Reason.NOT_ALLOWED);
        Account closed = given(new AccountEvent.Opened("Ana", 0), new AccountEvent.Closed());

        rejects(() -> closed.deposit(1), Rejection.Reason.NOT_ALLOWED);
        rejects(() -> closed.receive(UUID.randomUUID(), UUID.randomUUID(), 1), Rejection.Reason.NOT_ALLOWED);
    }

    private static void rejects(Runnable command, Rejection.Reason reason) {
        assertThatThrownBy(command::run).isInstanceOfSatisfying(Rejection.class,
                e -> assertThat(e.reason()).isEqualTo(reason));
    }
}
