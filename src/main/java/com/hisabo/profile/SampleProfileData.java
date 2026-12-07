package com.hisabo.profile;

import com.hisabo.api.PlanningController.*;
import com.hisabo.domain.Ledger.*;
import com.hisabo.mortgage.Mortgage;
import com.hisabo.service.DemoData;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.*;

/** Fictional examples anchored to the creation date. */
final class SampleProfileData {
  private SampleProfileData() {}

  static BigDecimal amount(String value) {
    return new BigDecimal(value);
  }

  static UUID id() {
    return UUID.randomUUID();
  }

  static Year ledger(LocalDate today) {
    Year year = DemoData.create(today);
    Month current = year.months().get(today.getMonthValue() - 1);
    Instant at = today.atStartOfDay().toInstant(ZoneOffset.UTC);
    current
        .transactions()
        .add(
            new Transaction(
                id(),
                Type.EXPENSE,
                "Target refund",
                amount("-48.25"),
                "SHOPPING",
                Account.CHECKING,
                today,
                at,
                at,
                "Returned an unused household item.",
                "refund,home",
                true));
    current
        .transactions()
        .add(
            new Transaction(
                id(),
                Type.EXPENSE,
                "Netflix",
                amount("15.49"),
                "LIFESTYLE",
                Account.CREDIT,
                today,
                at,
                at,
                "Monthly subscription.",
                "subscription",
                false));
    current
        .transactions()
        .add(
            new Transaction(
                id(),
                Type.EXPENSE,
                "ShopRite",
                amount("87.60"),
                "FOOD",
                Account.CHECKING,
                today,
                at,
                at,
                "Weekly groceries.",
                "groceries",
                true));
    current.budgets().put("SHOPPING", amount("40"));
    year.deletedTransactions()
        .add(
            new Transaction(
                id(),
                Type.EXPENSE,
                "Sample duplicate coffee",
                amount("6.50"),
                "FOOD",
                Account.CHECKING,
                today,
                at,
                at,
                "Restore this to try recovery.",
                "example",
                false));
    return year;
  }

  static Plan planning(LocalDate today) {
    UUID checking = id(), savings = id(), cash = id();
    List<ManualAccount> accounts =
        List.of(
            new ManualAccount(
                checking,
                AccountType.CHECKING,
                "Everyday checking",
                "Chase",
                amount("4200"),
                false),
            new ManualAccount(
                savings, AccountType.SAVINGS, "Emergency savings", "Ally", amount("8500"), false),
            new ManualAccount(cash, AccountType.CASH, "Cash wallet", "", amount("120"), false),
            new ManualAccount(
                id(), AccountType.CHECKING, "Old checking", "Sample bank", amount("0"), true));
    List<AccountActivity> activity =
        List.of(
            new AccountActivity(
                id(),
                checking,
                savings,
                today.minusDays(3),
                "Monthly savings transfer",
                amount("500")),
            new AccountActivity(
                id(),
                checking,
                null,
                today.minusDays(2),
                "Statement reconciliation example",
                amount("-25")));
    List<Debt> debts =
        List.of(
            new Debt(
                id(),
                "Sample rewards card",
                "Credit card",
                amount("2800"),
                amount("22.99"),
                amount("90")),
            new Debt(
                id(),
                "Sample auto loan",
                "Auto loan",
                amount("12400"),
                amount("6.5"),
                amount("340")),
            new Debt(
                id(),
                "Sample student loan",
                "Student loan",
                amount("7200"),
                amount("4.25"),
                amount("150")));
    List<Goal> goals =
        List.of(
            new Goal(
                id(),
                "Emergency fund",
                amount("15000"),
                amount("8000"),
                today.plusMonths(12),
                false,
                List.of(new Movement(id(), today.minusDays(3), amount("1000")))),
            new Goal(
                id(),
                "Summer vacation",
                amount("4000"),
                amount("900"),
                today.plusMonths(7),
                false,
                List.of(
                    new Movement(id(), today.minusDays(8), amount("300")),
                    new Movement(id(), today.minusDays(1), amount("-50")))),
            new Goal(
                id(),
                "New laptop",
                amount("1500"),
                amount("1500"),
                today.plusMonths(1),
                false,
                List.of()),
            new Goal(
                id(),
                "Completed weekend trip",
                amount("600"),
                amount("600"),
                today.minusMonths(1),
                true,
                List.of()));
    List<FinanceEntry> entries =
        List.of(
            new FinanceEntry(
                id(), EntryType.INVESTMENT, "Index fund", amount("24500"), amount("20000"), null),
            new FinanceEntry(
                id(),
                EntryType.INVESTMENT,
                "Retirement account",
                amount("58000"),
                amount("49000"),
                null),
            new FinanceEntry(id(), EntryType.ASSET, "Sample home", amount("420000"), null, null),
            new FinanceEntry(id(), EntryType.ASSET, "Sample vehicle", amount("18000"), null, null),
            new FinanceEntry(
                id(),
                EntryType.PAYCHECK,
                "Primary paycheck",
                amount("3200"),
                null,
                today.plusDays(5)),
            new FinanceEntry(
                id(),
                EntryType.PAYCHECK,
                "Partner paycheck",
                amount("2400"),
                null,
                today.plusDays(12)),
            new FinanceEntry(
                id(),
                EntryType.PAYCHECK,
                "Next primary paycheck",
                amount("3200"),
                null,
                today.plusDays(19)),
            new FinanceEntry(
                id(),
                EntryType.BILL,
                "Mortgage and escrow",
                amount("2535"),
                null,
                today.plusDays(7)),
            new FinanceEntry(
                id(), EntryType.BILL, "Electricity", amount("145"), null, today.plusDays(3)),
            new FinanceEntry(
                id(), EntryType.BILL, "Internet", amount("75"), null, today.plusDays(10)),
            new FinanceEntry(
                id(), EntryType.BILL, "Car insurance", amount("135"), null, today.plusDays(16)));
    Map<String, List<IncomeSource>> income = new LinkedHashMap<>();
    for (int month = 1; month <= 12; month++) {
      income.put(
          YearMonth.of(today.getYear(), month).toString(),
          List.of(
              new IncomeSource(id(), "Primary salary", amount("6400")),
              new IncomeSource(id(), "Partner salary", amount("4800")),
              new IncomeSource(id(), "Freelance work", amount("400"))));
    }
    return new Plan(
        1,
        amount("200"),
        debts,
        goals,
        new Finance(amount("3675"), today, today.plusDays(30), entries),
        new Workspace(accounts, activity, income, Set.of()));
  }

  static Mortgage.Plan mortgage(LocalDate today) {
    LocalDate balanceDate = today.withDayOfMonth(1).minusMonths(1);
    var loan =
        new Mortgage.Loan(
            balanceDate.minusYears(2),
            balanceDate,
            amount("307000"),
            amount("5.75"),
            Mortgage.InterestConvention.MONTHLY,
            Mortgage.PaymentMode.PAYMENT,
            amount("2050"),
            null,
            amount("485"));
    var scenario =
        new Mortgage.Scenario(
            amount("250"),
            YearMonth.from(balanceDate.plusMonths(1)).toString(),
            BigDecimal.ZERO,
            null,
            List.of(
                new Mortgage.OneTimePayment(id(), balanceDate.plusDays(5), amount("1000")),
                new Mortgage.OneTimePayment(id(), balanceDate.plusDays(12), amount("1500"))));
    return new Mortgage.Plan(
        1,
        loan,
        scenario,
        List.of(
            new Mortgage.Improvement(
                id(),
                today.minusDays(20),
                "Kitchen",
                "Sample appliance replacement",
                amount("1800"))),
        new Mortgage.HomeSale(
            amount("420000"),
            today.plusMonths(6),
            null,
            amount("5"),
            amount("4500"),
            amount("1000"),
            BigDecimal.ZERO,
            true,
            amount("3000")));
  }
}
