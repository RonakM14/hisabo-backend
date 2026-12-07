package com.hisabo.mortgage;

import com.hisabo.mortgage.Mortgage.*;
import java.math.*;
import java.time.*;
import java.util.*;

public final class MortgageCalculator {
  private static final MathContext MC = MathContext.DECIMAL128;
  private static final BigDecimal ZERO = new BigDecimal("0.00");

  private MortgageCalculator() {}

  public static Analysis analyze(Loan loan, Scenario scenario, List<Improvement> improvements) {
    validate(loan, scenario);
    BigDecimal rate = monthlyRate(loan);
    BigDecimal payment;
    if (loan.paymentMode() == PaymentMode.PAYMENT) payment = cents(loan.monthlyPayment());
    else if (rate.signum() == 0)
      payment =
          loan.balance()
              .divide(BigDecimal.valueOf(loan.remainingMonths()), 2, RoundingMode.HALF_UP);
    else {
      BigDecimal growth = BigDecimal.ONE.add(rate).pow(loan.remainingMonths(), MC);
      payment =
          loan.balance()
              .multiply(rate, MC)
              .multiply(growth, MC)
              .divide(growth.subtract(BigDecimal.ONE), 2, RoundingMode.HALF_UP);
    }
    if (loan.balance().signum() > 0 && payment.compareTo(cents(loan.balance().multiply(rate))) <= 0)
      throw new IllegalArgumentException(
          "The monthly principal-and-interest payment must exceed the first month's interest. Check"
              + " the amount or remaining term.");
    Schedule baseline = schedule(loan, payment, rate, Scenario.empty(), new ArrayList<>());
    var paymentResults = new ArrayList<OneTimePaymentResult>();
    Schedule accelerated = schedule(loan, payment, rate, scenario, paymentResults);
    Schedule monthlyOnly =
        scenario.oneTimePayments().isEmpty() && scenario.oneTimeExtra().signum() == 0
            ? accelerated
            : schedule(
                loan,
                payment,
                rate,
                new Scenario(
                    scenario.monthlyExtra(),
                    scenario.extraStartMonth(),
                    ZERO,
                    null,
                    List.of(),
                    scenario.escrowEntries(),
                    withoutDatedOverrides(loan, scenario)),
                new ArrayList<>());
    var impact =
        new OneTimeImpact(
            paymentResults.stream()
                .map(OneTimePaymentResult::requested)
                .reduce(ZERO, BigDecimal::add),
            paymentResults.stream()
                .map(OneTimePaymentResult::applied)
                .reduce(ZERO, BigDecimal::add),
            monthlyOnly.interest().subtract(accelerated.interest()),
            monthlyOnly.months() - accelerated.months(),
            List.copyOf(paymentResults));
    var notes = new ArrayList<String>();
    var housing = MortgageEscrow.project(loan, scenario, accelerated);
    notes.add(
        "Projection from the stated balance after a monthly payment; the next full monthly payment"
            + " is one month later. The rate and scheduled payment stay fixed.");
    notes.add(
        "Dated one-time payments reduce principal on their entered date. Undated monthly totals"
            + " apply at month-end. Regular interest equals the remaining principal before the"
            + " scheduled payment multiplied by the effective monthly rate, rounded to cents.");
    notes.add(
        "One-time payment savings compare with the same plan including monthly extras, but without"
            + " one-time payments. The interest rate stays unchanged. Do not re-enter payments"
            + " already included in your balance snapshot.");
    notes.add(
        "Future interest only. Taxes, insurance, fees, prepayment penalties, rate changes, and home"
            + " improvements are excluded from loan interest and savings.");
    notes.add(
        "Monthly escrow changes affect projected housing payments, not principal, interest, or"
            + " payoff dates. Housing totals cover scheduled payments from the balance snapshot"
            + " through payoff, not recorded payment history. Taxes and insurance may continue"
            + " after payoff; they are not treated as savings.");
    if (!scenario.principalOverrides().isEmpty())
      notes.add(
          "Edited monthly extra-principal totals replace recurring and one-time extras for that"
              + " month only. The one-time comparison removes dated payments and their share of"
              + " edited monthly totals, while keeping the undated remainder and recurring plan.");
    if (paymentResults.stream().anyMatch(p -> p.status() == PaymentStatus.NOT_APPLIED))
      notes.add(
          "One or more one-time payments are not applied because the mortgage is paid off or that"
              + " month's edited extra-principal total limits them.");
    if (scenario.monthlyExtra().signum() > 0
        && YearMonth.parse(scenario.extraStartMonth())
            .isAfter(YearMonth.from(accelerated.payoffDate())))
      notes.add("Monthly extra payments start after payoff, so they are not applied.");
    return new Analysis(
        payment,
        housing.months().isEmpty()
            ? ZERO
            : housing.months().stream()
                .filter(m -> m.principalAndInterest().signum() > 0)
                .findFirst()
                .map(m -> m.principalAndInterest().add(m.escrow()))
                .orElse(ZERO),
        baseline,
        accelerated,
        baseline.interest().subtract(accelerated.interest()),
        baseline.months() - accelerated.months(),
        improvements.stream().map(Improvement::amount).reduce(ZERO, BigDecimal::add),
        impact,
        housing,
        notes);
  }

  // Removing dated payments must also remove their share of an edited combined total.
  // Otherwise the comparison silently pays the same money again at month-end.
  private static List<PrincipalOverride> withoutDatedOverrides(Loan loan, Scenario scenario) {
    var dated = new HashMap<String, BigDecimal>();
    for (var item : oneTimePayments(loan, scenario))
      dated.merge(YearMonth.from(item.date()).toString(), item.amount(), BigDecimal::add);
    return scenario.principalOverrides().stream()
        .map(
            item ->
                new PrincipalOverride(
                    item.month(),
                    item.amount().subtract(dated.getOrDefault(item.month(), ZERO)).max(ZERO)))
        .toList();
  }

  private static final class Event {
    int regularNumber;
    BigDecimal monthly = ZERO;
    final List<OneTimePayment> dated = new ArrayList<>();
  }

  private static Schedule schedule(
      Loan loan,
      BigDecimal payment,
      BigDecimal rate,
      Scenario scenario,
      List<OneTimePaymentResult> results) {
    var events = new TreeMap<LocalDate, Event>();
    var overrides = new HashMap<String, BigDecimal>();
    var monthlyParts = new HashMap<String, BigDecimal>();
    var datedTotals = new HashMap<String, BigDecimal>();
    var oneTime = oneTimePayments(loan, scenario);
    for (var item : oneTime)
      datedTotals.merge(YearMonth.from(item.date()).toString(), item.amount(), BigDecimal::add);
    for (var item : scenario.principalOverrides()) overrides.put(item.month(), item.amount());
    YearMonth start =
        scenario.monthlyExtra().signum() > 0 ? YearMonth.parse(scenario.extraStartMonth()) : null;
    // Recurring extras keep their regular due date. An edited combined monthly total
    // retains dated entries and puts its undated remainder at month-end.
    for (int n = 1; n <= 600; n++) {
      LocalDate date = loan.balanceDate().plusMonths(n);
      var event = events.computeIfAbsent(date, ignored -> new Event());
      event.regularNumber = n;
      String month = YearMonth.from(date).toString();
      if (!overrides.containsKey(month) && start != null && !YearMonth.from(date).isBefore(start))
        event.monthly = scenario.monthlyExtra();
    }
    for (var item : scenario.principalOverrides()) {
      String month = item.month();
      BigDecimal remainder =
          item.amount().subtract(datedTotals.getOrDefault(month, ZERO)).max(ZERO);
      monthlyParts.put(month, remainder);
      events.computeIfAbsent(YearMonth.parse(month).atEndOfMonth(), ignored -> new Event())
              .monthly =
          remainder;
    }
    for (var item : oneTime)
      events.computeIfAbsent(item.date(), ignored -> new Event()).dated.add(item);
    var usedDated = new HashMap<String, BigDecimal>();
    var rows = new ArrayList<Payment>();
    BigDecimal balance = cents(loan.balance()),
        interestTotal = ZERO,
        paid = ZERO,
        extras = ZERO,
        accrued = BigDecimal.ZERO;
    LocalDate previous = loan.balanceDate(), payoff = loan.balanceDate();
    int period = 1, elapsedMonths = 0;
    for (var entry : events.entrySet()) {
      LocalDate date = entry.getKey();
      Event event = entry.getValue();
      if (balance.signum() <= 0) {
        for (var item : event.dated) results.add(result(item, ZERO, ZERO));
        continue;
      }
      LocalDate periodStart = loan.balanceDate().plusMonths(period - 1);
      LocalDate periodEnd = loan.balanceDate().plusMonths(period);
      long days = java.time.temporal.ChronoUnit.DAYS.between(previous, date);
      long periodDays = java.time.temporal.ChronoUnit.DAYS.between(periodStart, periodEnd);
      accrued =
          accrued.add(
              balance
                  .multiply(rate, MC)
                  .multiply(BigDecimal.valueOf(days), MC)
                  .divide(BigDecimal.valueOf(periodDays), MC));
      previous = date;
      BigDecimal opening = balance, interest = ZERO, principal = ZERO, regular = ZERO;
      if (event.regularNumber > 0) {
        // Match monthly statements: charge the monthly rate on principal remaining
        // after extras posted before this due date. Do not prorate regular interest by day.
        interest = cents(balance.multiply(rate, MC));
        accrued = BigDecimal.ZERO;
        regular =
            loan.paymentMode() == PaymentMode.TERM && event.regularNumber == loan.remainingMonths()
                ? balance.add(interest)
                : payment.min(balance.add(interest));
        principal = regular.subtract(interest);
        balance = balance.subtract(principal);
        period++;
      }
      BigDecimal extra = cents(event.monthly).min(balance);
      balance = balance.subtract(extra);
      String month = YearMonth.from(date).toString();
      for (var item : event.dated) {
        BigDecimal available = balance;
        if (overrides.containsKey(month))
          available =
              available.min(
                  overrides
                      .get(month)
                      .subtract(monthlyParts.get(month))
                      .subtract(usedDated.getOrDefault(month, ZERO))
                      .max(ZERO));
        BigDecimal applied = cents(item.amount()).min(available);
        usedDated.merge(month, applied, BigDecimal::add);
        balance = balance.subtract(applied);
        extra = extra.add(applied);
        results.add(result(item, applied, balance));
      }
      // An early principal payoff also settles interest accrued up to that date.
      if (balance.signum() == 0 && event.regularNumber == 0) {
        interest = cents(accrued);
        regular = interest;
        accrued = BigDecimal.ZERO;
      }
      interestTotal = interestTotal.add(interest);
      paid = paid.add(regular).add(extra);
      extras = extras.add(extra);
      if (event.regularNumber > 0 || extra.signum() > 0 || overrides.containsKey(month)) {
        rows.add(
            new Payment(
                event.regularNumber,
                date,
                opening,
                regular.add(extra),
                interest,
                principal,
                extra,
                balance,
                interestTotal));
        payoff = date;
        elapsedMonths =
            Math.max(
                1,
                (int)
                    java.time.temporal.ChronoUnit.MONTHS.between(
                        YearMonth.from(loan.balanceDate()), YearMonth.from(date)));
      }
    }
    if (balance.signum() > 0)
      throw new IllegalArgumentException(
          "This loan would take more than 50 years to repay at that monthly payment. Enter a higher"
              + " payment or a shorter remaining term.");
    return new Schedule(elapsedMonths, payoff, interestTotal, paid, extras, List.copyOf(rows));
  }

  private static OneTimePaymentResult result(
      OneTimePayment item, BigDecimal applied, BigDecimal balance) {
    return new OneTimePaymentResult(
        item.id(),
        item.date(),
        item.date(),
        cents(item.amount()),
        applied,
        balance,
        applied.signum() == 0
            ? PaymentStatus.NOT_APPLIED
            : applied.compareTo(item.amount()) < 0
                ? PaymentStatus.PARTIALLY_APPLIED
                : PaymentStatus.APPLIED);
  }

  public static BigDecimal monthlyRate(Loan loan) {
    if (loan.interestConvention() == InterestConvention.CANADIAN_SEMIANNUAL)
      return BigDecimal.valueOf(Math.expm1(Math.log1p(loan.annualRate().doubleValue() / 200) / 6));
    return loan.annualRate().divide(BigDecimal.valueOf(1200), MC);
  }

  /** Preserve the old month-only entry on that month's anchored regular payment date. */
  public static List<OneTimePayment> oneTimePayments(Loan loan, Scenario scenario) {
    var payments = new ArrayList<>(scenario.oneTimePayments());
    if (scenario.oneTimeExtra().signum() > 0) {
      long months =
          java.time.temporal.ChronoUnit.MONTHS.between(
              YearMonth.from(loan.balanceDate()), YearMonth.parse(scenario.oneTimeMonth()));
      payments.add(
          new OneTimePayment(
              UUID.fromString("00000000-0000-0000-0000-000000000001"),
              loan.balanceDate().plusMonths(months),
              scenario.oneTimeExtra()));
    }
    return payments.stream().sorted(Comparator.comparing(OneTimePayment::date)).toList();
  }

  public static Scenario canonicalScenario(Loan loan, Scenario scenario) {
    return new Scenario(
        scenario.monthlyExtra(),
        scenario.extraStartMonth(),
        BigDecimal.ZERO,
        null,
        loan == null ? scenario.oneTimePayments() : oneTimePayments(loan, scenario),
        scenario.escrowEntries().stream()
            .sorted(Comparator.comparing(EscrowChange::month))
            .toList(),
        scenario.principalOverrides().stream()
            .sorted(Comparator.comparing(PrincipalOverride::month))
            .toList());
  }

  public static LocalDate applicationDate(LocalDate balanceDate, LocalDate paymentDate) {
    return paymentDate;
  }

  public static void validate(Loan loan, Scenario scenario) {

    if (loan == null
        || scenario == null
        || loan.startDate() == null
        || loan.balanceDate() == null
        || loan.paymentMode() == null
        || loan.interestConvention() == null)
      throw new IllegalArgumentException(
          "Complete the mortgage dates, payment method, and interest convention.");
    if (loan.startDate().isAfter(loan.balanceDate()))
      throw new IllegalArgumentException(
          "Mortgage start date must be on or before the balance date.");
    checkDate(loan.startDate());
    checkDate(loan.balanceDate());
    amount(loan.balance(), false);
    amount(loan.monthlyEscrow(), false);
    if (loan.monthlyEscrow().compareTo(BigDecimal.valueOf(1000000)) > 0)
      throw new IllegalArgumentException("Monthly escrow cannot exceed 1,000,000.");
    MortgageEscrow.validate(scenario.escrowEntries());
    if (loan.annualRate() == null
        || loan.annualRate().signum() < 0
        || loan.annualRate().compareTo(BigDecimal.valueOf(30)) > 0
        || loan.annualRate().scale() > 6)
      throw new IllegalArgumentException(
          "Interest rate must be between 0 and 30 percent, with at most six decimals.");
    if (loan.paymentMode() == PaymentMode.PAYMENT) amount(loan.monthlyPayment(), true);
    if (loan.paymentMode() == PaymentMode.TERM
        && (loan.remainingMonths() == null
            || loan.remainingMonths() < 1
            || loan.remainingMonths() > 600))
      throw new IllegalArgumentException("Remaining term must be between 1 and 600 months.");
    amount(scenario.monthlyExtra(), false);
    amount(scenario.oneTimeExtra(), false);
    YearMonth next = YearMonth.from(loan.balanceDate().plusMonths(1));
    if (scenario.principalOverrides().size() > 600)
      throw new IllegalArgumentException("Use at most 600 monthly extra-principal totals.");
    var overrideMonths = new HashSet<String>();
    for (var entry : scenario.principalOverrides()) {
      if (entry == null
          || entry.month() == null
          || !entry.month().matches("\\d{4}-\\d{2}")
          || !overrideMonths.add(entry.month()))
        throw new IllegalArgumentException(
            "Choose a unique valid month for each extra-principal total.");
      amount(entry.amount(), false);
      checkMonth(entry.month(), BigDecimal.ONE, YearMonth.from(loan.balanceDate()));
      if (!YearMonth.parse(entry.month()).atEndOfMonth().isAfter(loan.balanceDate()))
        throw new IllegalArgumentException(
            "Monthly extra totals must apply after the balance snapshot.");
    }
    checkMonth(scenario.extraStartMonth(), scenario.monthlyExtra(), next);
    checkMonth(scenario.oneTimeMonth(), scenario.oneTimeExtra(), next);
    if (scenario.oneTimePayments().size() + (scenario.oneTimeExtra().signum() > 0 ? 1 : 0) > 500)
      throw new IllegalArgumentException(
          "A mortgage plan can contain up to 500 one-time payments.");
    var ids = new HashSet<UUID>();
    for (var item : scenario.oneTimePayments()) {
      if (item == null || item.id() == null || !ids.add(item.id()))
        throw new IllegalArgumentException("Each one-time payment must have a unique ID.");
      checkDate(item.date());
      amount(item.amount(), true);
      if (item.date().isBefore(loan.balanceDate())
          || item.date().equals(loan.balanceDate())
          || item.date().isAfter(loan.balanceDate().plusMonths(600)))
        throw new IllegalArgumentException(
            "One-time payment dates must be after the balance date and within the next 50 years."
                + " Payments already reflected in the balance must not be added again.");
    }
    if (scenario.oneTimeExtra().signum() > 0
        && ids.contains(UUID.fromString("00000000-0000-0000-0000-000000000001")))
      throw new IllegalArgumentException(
          "The legacy one-time payment duplicates a dated payment. Remove the legacy amount.");
  }

  public static void checkDate(LocalDate date) {
    if (date == null || date.getYear() < 1900 || date.getYear() > 2100)
      throw new IllegalArgumentException("Dates must be between 1900 and 2100.");
  }

  private static void checkMonth(String value, BigDecimal amount, YearMonth next) {
    if (amount.signum() == 0 && (value == null || value.isBlank())) return;
    try {
      YearMonth month = YearMonth.parse(value);
      if (month.isBefore(next) || month.isAfter(next.plusMonths(599)))
        throw new IllegalArgumentException(
            "Extra payment months must be within the next 50 years, starting with the next"
                + " payment.");
    } catch (DateTimeException | NullPointerException e) {
      throw new IllegalArgumentException("Choose a valid month for each extra principal payment.");
    }
  }

  public static void amount(BigDecimal amount, boolean positive) {
    if (amount == null
        || amount.scale() > 2
        || amount.signum() < 0
        || (positive && amount.signum() == 0)
        || amount.compareTo(BigDecimal.valueOf(100000000)) > 0)
      throw new IllegalArgumentException(
          "Enter an amount between "
              + (positive ? "0.01" : "0")
              + " and 100,000,000, with at most two decimal places.");
  }

  public static BigDecimal cents(BigDecimal value) {
    return value.setScale(2, RoundingMode.HALF_UP);
  }
}
