package com.hisabo.domain;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

public final class Ledger {
  private Ledger() {}

  public enum Type {
    INCOME,
    EXPENSE
  }

  public enum Category {
    HOUSING(Type.EXPENSE),
    FOOD(Type.EXPENSE),
    TRANSPORT(Type.EXPENSE),
    SHOPPING(Type.EXPENSE),
    LIFESTYLE(Type.EXPENSE),
    UTILITIES(Type.EXPENSE),
    SALARY(Type.INCOME),
    FREELANCE(Type.INCOME),
    OTHER_INCOME(Type.INCOME);
    public final Type type;

    Category(Type type) {
      this.type = type;
    }
  }

  public enum Account {
    CHECKING,
    CREDIT,
    CASH,
    SAVINGS
  }

  public record Transaction(
      UUID id,
      Type type,
      String description,
      BigDecimal amount,
      String category,
      Account account,
      LocalDate date,
      Instant createdAt,
      Instant updatedAt,
      String notes,
      String tags,
      boolean reviewed) {
    public Transaction(
        UUID id,
        Type type,
        String description,
        BigDecimal amount,
        String category,
        Account account,
        LocalDate date,
        Instant createdAt,
        Instant updatedAt) {
      this(
          id,
          type,
          description,
          amount,
          category,
          account,
          date,
          createdAt,
          updatedAt,
          "",
          "",
          false);
    }
  }

  public enum BudgetOrigin {
    UNSET,
    MANUAL,
    CARRIED
  }

  public record BudgetSummary(
      BigDecimal income, BigDecimal allocated, BigDecimal savings, BigDecimal shortfall) {}

  public record Month(
      int number,
      Map<String, BigDecimal> budgets,
      List<Transaction> transactions,
      BudgetOrigin budgetOrigin,
      String budgetSource) {
    public Month(int number, Map<String, BigDecimal> budgets, List<Transaction> transactions) {
      this(
          number,
          budgets,
          transactions,
          budgets.values().stream().anyMatch(v -> v.signum() != 0)
              ? BudgetOrigin.MANUAL
              : BudgetOrigin.UNSET,
          null);
    }

    @com.fasterxml.jackson.annotation.JsonProperty("budgetSummary")
    public BudgetSummary budgetSummary() {
      BigDecimal income =
          transactions.stream()
              .filter(t -> t.type() == Type.INCOME)
              .map(Transaction::amount)
              .reduce(BigDecimal.ZERO, BigDecimal::add)
              .setScale(2);
      BigDecimal allocated =
          budgets.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2);
      return new BudgetSummary(
          income,
          allocated,
          income.subtract(allocated).max(BigDecimal.ZERO).setScale(2),
          allocated.subtract(income).max(BigDecimal.ZERO).setScale(2));
    }
  }

  public record Year(
      int year,
      String currency,
      long revision,
      boolean demo,
      List<Month> months,
      List<Transaction> deletedTransactions) {
    public Year(int year, String currency, long revision, boolean demo, List<Month> months) {
      this(year, currency, revision, demo, months, new ArrayList<>());
    }
  }

  public record ReviewInput(
      @NotNull @PositiveOrZero Long revision,
      @NotEmpty @Size(max = 500) Set<@NotNull UUID> ids,
      boolean reviewed) {}

  public record TransactionInput(
      @NotNull @PositiveOrZero Long revision,
      @NotNull Type type,
      @NotBlank @Size(max = 120) String description,
      @NotNull
          @DecimalMin("-10000000.00")
          @DecimalMax("10000000.00")
          @Digits(integer = 8, fraction = 2)
          BigDecimal amount,
      @NotNull String category,
      @NotNull Account account,
      @NotNull LocalDate date,
      @Size(max = 1000) String notes,
      @Size(max = 200) String tags,
      Boolean reviewed) {
    public TransactionInput(
        Long revision,
        Type type,
        String description,
        BigDecimal amount,
        String category,
        Account account,
        LocalDate date) {
      this(revision, type, description, amount, category, account, date, null, null, null);
    }
  }

  /** Negative expenses are refunds in the same category, not additional income. */
  public static void validateTransactionAmount(Type type, BigDecimal amount) {
    if (type == null || amount == null)
      throw new IllegalArgumentException("Transaction type and amount are required.");
    if (amount.signum() == 0)
      throw new IllegalArgumentException("Transaction amount cannot be zero.");
    if (type == Type.INCOME && amount.signum() < 0)
      throw new IllegalArgumentException(
          "Income must be positive. For a refund, choose Expense and enter a negative amount.");
    if (amount.scale() > 2 || amount.abs().compareTo(new BigDecimal("10000000.00")) > 0)
      throw new IllegalArgumentException(
          "Amount must be within $10,000,000 and have at most two decimal places.");
  }

  public record BudgetInput(
      @NotNull @PositiveOrZero Long revision,
      @NotNull
          Map<
                  String,
                  @NotNull @DecimalMin("0") @DecimalMax("10000000.00")
                  @Digits(integer = 8, fraction = 2) BigDecimal>
              budgets) {}

  public static Year empty(int year) {
    List<Month> months = new ArrayList<>();
    for (int i = 1; i <= 12; i++) {
      Map<String, BigDecimal> budgets = new LinkedHashMap<>();
      for (Category c : Category.values())
        if (c.type == Type.EXPENSE) budgets.put(c.name(), BigDecimal.ZERO.setScale(2));
      months.add(new Month(i, budgets, new ArrayList<>()));
    }
    return new Year(year, "USD", 0, false, months);
  }
}
