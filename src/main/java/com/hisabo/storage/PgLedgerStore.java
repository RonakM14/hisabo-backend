package com.hisabo.storage;

import com.hisabo.domain.Ledger;
import com.hisabo.domain.Ledger.*;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

public final class PgLedgerStore extends XmlLedgerStore {
  private final PgWorkspace db;
  private final UUID profile;

  public PgLedgerStore(String dir, String id, PgWorkspace db) {
    super(dir);
    this.db = db;
    profile = id.equals("default") ? new UUID(0, 0) : UUID.fromString(id);
  }

  @Override
  public List<Integer> years() {
    List<Integer> result = new ArrayList<>();
    db.query(
        "SELECT yr FROM hisabo.ledgers WHERE profile_id=? ORDER BY yr DESC",
        r -> result.add(r.getInt(1)),
        profile);
    return result;
  }

  @Override
  public void seedIfEmpty(Year seed) {
    if (!years().contains(seed.year())) writeAtomic(seed);
  }

  @Override
  protected Year readUnlocked(int year) {
    Year[] result = {Ledger.empty(year)};
    db.query(
        "SELECT revision,demo FROM hisabo.ledgers WHERE profile_id=? AND yr=?",
        r -> {
          var months = new ArrayList<Month>();
          db.query(
              "SELECT * FROM hisabo.months WHERE profile_id=? AND yr=? ORDER BY month_no",
              m ->
                  months.add(
                      new Month(
                          m.getInt("month_no"),
                          new LinkedHashMap<>(),
                          new ArrayList<>(),
                          BudgetOrigin.valueOf(m.getString("budget_origin")),
                          m.getString("budget_source"))),
              profile,
              year);
          if (months.size() != 12) throw new StorageException("Incomplete ledger", null);
          db.query(
              "SELECT * FROM hisabo.budgets WHERE profile_id=? AND yr=? ORDER BY category",
              b ->
                  months
                      .get(b.getInt("month_no") - 1)
                      .budgets()
                      .put(
                          b.getString("category"), BigDecimal.valueOf(b.getLong("limit_cents"), 2)),
              profile,
              year);
          var deleted = new ArrayList<Transaction>();
          db.query(
              "SELECT * FROM hisabo.transactions WHERE profile_id=? AND yr=? ORDER BY position",
              t -> {
                var date = t.getObject("posted_on", LocalDate.class);
                (t.getBoolean("deleted")
                        ? deleted
                        : months.get(date.getMonthValue() - 1).transactions())
                    .add(
                        new Transaction(
                            t.getObject("id", UUID.class),
                            Type.valueOf(t.getString("kind")),
                            t.getString("description"),
                            BigDecimal.valueOf(t.getLong("cents"), 2),
                            t.getString("category"),
                            Account.valueOf(t.getString("account")),
                            date,
                            t.getTimestamp("created_at")
                                .toInstant()
                                .plusNanos(t.getInt("created_ns")),
                            t.getTimestamp("updated_at")
                                .toInstant()
                                .plusNanos(t.getInt("updated_ns")),
                            t.getString("notes"),
                            t.getString("tags"),
                            t.getBoolean("reviewed")));
              },
              profile,
              year);
          result[0] = new Year(year, "USD", r.getLong(1), r.getBoolean(2), months, deleted);
        },
        profile,
        year);
    return result[0];
  }

  @Override
  protected void writeAtomic(Year y) {
    int year = y.year();
    db.update(
        "INSERT INTO hisabo.profiles(id,label) VALUES (?,?) ON CONFLICT(owner_id,id) DO NOTHING",
        profile,
        profile.toString());
    db.update(
        "INSERT INTO hisabo.ledgers(profile_id,yr,revision,demo) VALUES (?,?,?,?) ON"
            + " CONFLICT(owner_id,profile_id,yr) DO UPDATE SET"
            + " revision=excluded.revision,demo=excluded.demo",
        profile,
        year,
        y.revision(),
        y.demo());
    for (String table : List.of("months", "budgets", "transactions"))
      db.update("DELETE FROM hisabo." + table + " WHERE profile_id=? AND yr=?", profile, year);
    int position = 0;
    for (var m : y.months()) {
      db.update(
          "INSERT INTO hisabo.months(profile_id,yr,month_no,budget_origin,budget_source) VALUES"
              + " (?,?,?,?,?)",
          profile,
          year,
          m.number(),
          m.budgetOrigin().name(),
          m.budgetSource());
      m.budgets()
          .forEach(
              (category, amount) ->
                  db.update(
                      "INSERT INTO hisabo.budgets(profile_id,yr,month_no,category,limit_cents)"
                          + " VALUES (?,?,?,?,?)",
                      profile,
                      year,
                      m.number(),
                      category,
                      amount.movePointRight(2).longValueExact()));
      for (var t : m.transactions()) save(year, t, false, position++);
    }
    for (var t : y.deletedTransactions()) save(year, t, true, position++);
  }

  private void save(int year, Transaction t, boolean deleted, int position) {
    db.update(
        """
        INSERT INTO hisabo.transactions(profile_id,yr,id,kind,category,account,posted_on,cents,description,notes,tags,reviewed,deleted,created_at,updated_at,position,created_ns,updated_ns)
        VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
        """,
        profile,
        year,
        t.id(),
        t.type().name(),
        t.category(),
        t.account().name(),
        t.date(),
        t.amount().movePointRight(2).longValueExact(),
        t.description(),
        t.notes(),
        t.tags(),
        t.reviewed(),
        deleted,
        stamp(t.createdAt()),
        stamp(t.updatedAt()),
        position,
        t.createdAt().getNano() % 1000,
        t.updatedAt().getNano() % 1000);
  }

  private Timestamp stamp(Instant time) {
    return Timestamp.from(time.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
  }
}
