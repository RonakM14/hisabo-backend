package com.hisabo.mortgage;

import com.hisabo.mortgage.Mortgage.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Escrow is a housing cost, never a principal payment or interest-saving benefit. */
public final class MortgageEscrow {
  private static final BigDecimal ZERO = new BigDecimal("0.00");

  private MortgageEscrow() {}

  public static void validate(List<EscrowChange> changes) {
    if (changes.size() > 1200)
      throw new IllegalArgumentException("Use at most 1,200 monthly escrow entries.");
    var months = new HashSet<String>();
    for (var entry : changes) {
      if (entry == null || entry.scope() == null)
        throw new IllegalArgumentException("Choose how each escrow amount applies.");
      try {
        YearMonth month = YearMonth.parse(entry.month());
        if (!month.toString().equals(entry.month())
            || month.getYear() < 1900
            || month.getYear() > 2100)
          throw new IllegalArgumentException("Escrow months must be between 1900 and 2100.");
      } catch (DateTimeException | NullPointerException e) {
        throw new IllegalArgumentException("Choose a valid month for each escrow amount.");
      }
      if (!months.add(entry.month()))
        throw new IllegalArgumentException(
            "Only one escrow amount can be set for each month. Edit the existing entry.");
      MortgageCalculator.amount(entry.amount(), false);
      if (entry.amount().compareTo(BigDecimal.valueOf(1000000)) > 0)
        throw new IllegalArgumentException("Monthly escrow cannot exceed 1,000,000.");
    }
  }

  public static EscrowChange source(List<EscrowChange> changes, String month) {
    EscrowChange source = null;
    for (var entry : changes) {
      if (entry.month().equals(month)) return entry;
      if (entry.scope() == EscrowScope.FROM_MONTH
          && entry.month().compareTo(month) < 0
          && (source == null || entry.month().compareTo(source.month()) > 0)) source = entry;
    }
    return source;
  }

  public static HousingProjection project(Loan loan, Scenario scenario, Schedule schedule) {
    var monthly = new TreeMap<String, HousingMonth>();
    var annual = new TreeMap<Integer, HousingYear>();
    BigDecimal escrowTotal = ZERO, total = ZERO;
    for (var payment : schedule.payments()) {
      String month = YearMonth.from(payment.date()).toString();
      var source = source(scenario.escrowEntries(), month);
      BigDecimal escrow =
          payment.number() > 0
              ? MortgageCalculator.cents(source == null ? loan.monthlyEscrow() : source.amount())
              : ZERO;
      BigDecimal regular = payment.payment().subtract(payment.extraPrincipal());
      BigDecimal housing = payment.payment().add(escrow);
      var prior = monthly.get(month);
      monthly.put(
          month,
          new HousingMonth(
              payment.date(),
              regular.add(prior == null ? ZERO : prior.principalAndInterest()),
              payment.extraPrincipal().add(prior == null ? ZERO : prior.extraPrincipal()),
              escrow.add(prior == null ? ZERO : prior.escrow()),
              housing.add(prior == null ? ZERO : prior.totalPayment()),
              payment.balance(),
              source == null ? null : source.month(),
              source == null ? null : source.scope()));
      escrowTotal = escrowTotal.add(escrow);
      total = total.add(housing);
      int year = payment.date().getYear();
      var previous = annual.getOrDefault(year, new HousingYear(year, 0, ZERO, ZERO, ZERO, ZERO));
      annual.put(
          year,
          new HousingYear(
              year,
              previous.payments() + (payment.number() > 0 ? 1 : 0),
              previous.principalAndInterest().add(regular),
              previous.extraPrincipal().add(payment.extraPrincipal()),
              previous.escrow().add(escrow),
              previous.totalPayment().add(housing)));
    }
    return new HousingProjection(
        escrowTotal, total, List.copyOf(monthly.values()), List.copyOf(annual.values()));
  }

  /** Older clients omit monthly schedules. Preserve each omitted schedule independently. */
  public static Scenario preserveOmitted(Scenario input, Scenario saved) {
    return new Scenario(
        input.monthlyExtra(),
        input.extraStartMonth(),
        input.oneTimeExtra(),
        input.oneTimeMonth(),
        input.oneTimePayments(),
        input.escrowChanges() == null ? saved.escrowEntries() : input.escrowEntries(),
        input.extraPrincipalOverrides() == null
            ? saved.principalOverrides()
            : input.principalOverrides());
  }

  /** API clients may add dated extras without updating an unchanged combined monthly total. */
  public static Scenario syncDatedChanges(
      Loan savedLoan, Scenario saved, Loan loan, Scenario input) {
    if (savedLoan == null) return input;
    var before = datedTotals(savedLoan, saved);
    var after = datedTotals(loan, input);
    var oldOverrides = new java.util.HashMap<String, BigDecimal>();
    for (var entry : saved.principalOverrides()) oldOverrides.put(entry.month(), entry.amount());
    var adjusted =
        input.principalOverrides().stream()
            .map(
                entry -> {
                  BigDecimal prior = oldOverrides.get(entry.month());
                  BigDecimal oldDated = before.getOrDefault(entry.month(), ZERO);
                  BigDecimal newDated = after.getOrDefault(entry.month(), ZERO);
                  if (prior == null
                      || entry.amount().compareTo(prior) != 0
                      || oldDated.compareTo(newDated) == 0) return entry;
                  return new PrincipalOverride(
                      entry.month(), prior.subtract(oldDated).max(ZERO).add(newDated));
                })
            .toList();
    return new Scenario(
        input.monthlyExtra(),
        input.extraStartMonth(),
        input.oneTimeExtra(),
        input.oneTimeMonth(),
        input.oneTimePayments(),
        input.escrowEntries(),
        adjusted);
  }

  private static java.util.Map<String, BigDecimal> datedTotals(Loan loan, Scenario scenario) {
    var totals = new java.util.HashMap<String, BigDecimal>();
    for (var item : MortgageCalculator.oneTimePayments(loan, scenario))
      totals.merge(YearMonth.from(item.date()).toString(), item.amount(), BigDecimal::add);
    return totals;
  }
}
