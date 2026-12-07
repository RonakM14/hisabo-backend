package com.hisabo.api;

import static java.nio.file.StandardCopyOption.*;

import com.hisabo.profile.ProfileService;
import com.hisabo.storage.XmlLedgerStore.ConflictException;
import com.hisabo.storage.XmlLedgerStore.StorageException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/profiles/{profile}/planning")
public class PlanningController {
  public record Debt(
      @NotNull UUID id,
      @NotBlank @Size(max = 80) String name,
      @NotBlank @Size(max = 40) String type,
      @NotNull @DecimalMin("0") @DecimalMax("100000000") @Digits(integer = 9, fraction = 2)
          BigDecimal balance,
      @NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 4)
          BigDecimal rate,
      @NotNull @DecimalMin("0.01") @DecimalMax("100000000") @Digits(integer = 9, fraction = 2)
          BigDecimal minimum) {}

  public record Movement(
      @NotNull UUID id,
      @NotNull LocalDate date,
      @NotNull @DecimalMin("-100000000") @DecimalMax("100000000") @Digits(integer = 9, fraction = 2)
          BigDecimal amount) {}

  public record Goal(
      @NotNull UUID id,
      @NotBlank @Size(max = 80) String name,
      @NotNull @DecimalMin("0.01") @DecimalMax("100000000") @Digits(integer = 9, fraction = 2)
          BigDecimal target,
      @NotNull @DecimalMin("0") @DecimalMax("100000000") @Digits(integer = 9, fraction = 2)
          BigDecimal starting,
      LocalDate deadline,
      boolean archived,
      @NotNull @Size(max = 500) List<@NotNull @Valid Movement> movements) {}

  public enum EntryType {
    INVESTMENT,
    ASSET,
    LIABILITY,
    PAYCHECK,
    BILL
  }

  public record FinanceEntry(
      @NotNull UUID id,
      @NotNull EntryType type,
      @NotBlank @Size(max = 80) String name,
      @NotNull @DecimalMin("0") @DecimalMax("100000000") @Digits(integer = 9, fraction = 2)
          BigDecimal amount,
      @DecimalMin("0") @DecimalMax("100000000") @Digits(integer = 9, fraction = 2) BigDecimal cost,
      LocalDate date) {}

  public record Finance(
      @NotNull @DecimalMin("-100000000") @DecimalMax("100000000") @Digits(integer = 9, fraction = 2)
          BigDecimal openingBalance,
      LocalDate forecastStart,
      LocalDate forecastEnd,
      @NotNull @Size(max = 500) List<@NotNull @Valid FinanceEntry> entries) {}

  public enum AccountType {
    CHECKING,
    SAVINGS,
    CASH,
    CREDIT,
    LOAN,
    INVESTMENT
  }

  public record ManualAccount(
      @NotNull UUID id,
      @NotNull AccountType type,
      @NotBlank @Size(max = 80) String name,
      @Size(max = 80) String institution,
      @NotNull @DecimalMin("-100000000") @DecimalMax("100000000") @Digits(integer = 9, fraction = 2)
          BigDecimal opening,
      boolean archived) {}

  public record AccountActivity(
      @NotNull UUID id,
      @NotNull UUID account,
      UUID destination,
      @NotNull LocalDate date,
      @NotBlank @Size(max = 120) String note,
      @NotNull @DecimalMin("-100000000") @DecimalMax("100000000") @Digits(integer = 9, fraction = 2)
          BigDecimal amount) {}

  public record IncomeSource(
      @NotNull UUID id,
      @NotBlank @Size(max = 80) String name,
      @NotNull @DecimalMin("0.01") @DecimalMax("100000000") @Digits(integer = 9, fraction = 2)
          BigDecimal amount) {}

  public record Workspace(
      @NotNull @Size(max = 100) List<@NotNull @Valid ManualAccount> accounts,
      @NotNull @Size(max = 3000) List<@NotNull @Valid AccountActivity> activity,
      @NotNull @Size(max = 1200)
          Map<
                  @Pattern(regexp = "[0-9]{4}-(0[1-9]|1[0-2])") String,
                  @NotNull @Size(max = 40) List<@NotNull @Valid IncomeSource>>
              income,
      @NotNull @Size(max = 8) Set<@NotBlank @Size(max = 24) String> hiddenCards) {}

  public record Plan(
      @PositiveOrZero long revision,
      @NotNull @DecimalMin("0") @DecimalMax("100000000") @Digits(integer = 9, fraction = 2)
          BigDecimal extra,
      @NotNull @Size(max = 100) List<@NotNull @Valid Debt> debts,
      @NotNull @Size(max = 50) List<@NotNull @Valid Goal> goals,
      @Valid Finance finance,
      @Valid Workspace workspace) {}

  private final ProfileService profiles;
  private final ObjectMapper json = new ObjectMapper();

  public PlanningController(ProfileService profiles) {
    this.profiles = profiles;
  }

  @GetMapping
  public Plan read(@PathVariable String profile) {
    return profiles.withProfile(profile, (dir, name) -> load(dir.resolve("planning.json")));
  }

  @PutMapping
  public Plan save(@PathVariable String profile, @RequestBody @Valid Plan input) {
    validate(input);
    return profiles.withProfile(
        profile,
        (dir, name) -> {
          Path file = dir.resolve("planning.json");
          Plan current = load(file);
          if (current.revision() != input.revision())
            throw new ConflictException(
                "This plan changed in another window. Reload before saving.");
          Plan next =
              new Plan(
                  input.revision() + 1,
                  input.extra(),
                  input.debts(),
                  input.goals(),
                  input.finance() == null ? current.finance() : input.finance(),
                  input.workspace() == null ? current.workspace() : input.workspace());
          try {
            Files.createDirectories(dir);
            Path temp = Files.createTempFile(dir, ".planning-", ".tmp");
            try {
              Files.write(temp, json.writeValueAsBytes(next));
              Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
            } finally {
              Files.deleteIfExists(temp);
            }
            return next;
          } catch (IOException e) {
            throw new StorageException("Could not save planning data.", e);
          }
        });
  }

  private Plan load(Path path) {
    if (!Files.exists(path)) return new Plan(0, BigDecimal.ZERO, List.of(), List.of(), null, null);
    try {
      return json.readValue(Files.readAllBytes(path), Plan.class);
    } catch (Exception e) {
      throw new StorageException("Could not read planning data.", e);
    }
  }

  private static void validate(Plan plan) {
    var ids = new HashSet<UUID>();
    for (var debt : plan.debts())
      if (!ids.add(debt.id())) throw new IllegalArgumentException("Duplicate debt.");
    for (var goal : plan.goals()) {
      if (!ids.add(goal.id())) throw new IllegalArgumentException("Duplicate goal.");
      var ordered = goal.movements().stream().sorted(Comparator.comparing(Movement::date)).toList();
      BigDecimal balance = goal.starting();
      for (var movement : ordered) {
        if (!ids.add(movement.id()) || movement.amount().signum() == 0)
          throw new IllegalArgumentException(
              "Each savings entry needs a unique ID and a nonzero amount.");
        if (movement.date().isAfter(LocalDate.now()))
          throw new IllegalArgumentException("Savings entry dates cannot be in the future.");
        balance = balance.add(movement.amount());
        if (balance.signum() < 0)
          throw new IllegalArgumentException(
              "A withdrawal cannot exceed savings available on its date.");
      }
    }
    if (plan.finance() != null) {
      var start = plan.finance().forecastStart();
      var end = plan.finance().forecastEnd();
      if ((start == null) != (end == null) || (start != null && end.isBefore(start)))
        throw new IllegalArgumentException("Choose a valid forecast date range.");
      for (var entry : plan.finance().entries()) {
        if (!ids.add(entry.id())) throw new IllegalArgumentException("Duplicate finance entry.");
        boolean scheduled = entry.type() == EntryType.PAYCHECK || entry.type() == EntryType.BILL;
        if (scheduled && (entry.date() == null || entry.amount().signum() == 0))
          throw new IllegalArgumentException("Scheduled entries need a date and positive amount.");
        if (!scheduled && entry.date() != null)
          throw new IllegalArgumentException("Only scheduled entries have a payment date.");
        if (entry.cost() != null && entry.type() != EntryType.INVESTMENT)
          throw new IllegalArgumentException("Only investments have a cost basis.");
      }
    }
    if (plan.workspace() != null) {
      var workspace = plan.workspace();
      var accountIds = new HashSet<UUID>();
      for (var account : workspace.accounts())
        if (!accountIds.add(account.id())) throw new IllegalArgumentException("Duplicate account.");
      var activityIds = new HashSet<UUID>();
      for (var entry : workspace.activity()) {
        if (!activityIds.add(entry.id())
            || !accountIds.contains(entry.account())
            || entry.amount().signum() == 0
            || entry.date().isAfter(LocalDate.now()))
          throw new IllegalArgumentException(
              "Account activity needs a valid account, amount and date.");
        if (entry.destination() != null
            && (!accountIds.contains(entry.destination())
                || entry.account().equals(entry.destination())
                || entry.amount().signum() < 0))
          throw new IllegalArgumentException(
              "Transfers require two different accounts and a positive amount.");
      }
      for (var sources : workspace.income().values()) {
        var incomeIds = new HashSet<UUID>();
        for (var source : sources)
          if (!incomeIds.add(source.id()))
            throw new IllegalArgumentException("Duplicate income source.");
      }
    }
  }
}
