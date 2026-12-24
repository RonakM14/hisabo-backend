package com.hisabo.storage;

import static java.nio.file.StandardOpenOption.*;

import com.hisabo.domain.Ledger;
import com.hisabo.domain.Ledger.*;
import java.io.*;
import java.math.BigDecimal;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import org.w3c.dom.*;

/**
 * One authoritative XML file per year. All read/modify/write operations share a process and OS
 * lock.
 */
@Repository
public class XmlLedgerStore {
  private final Path directory;
  private final ReentrantLock mutex = new ReentrantLock(true);

  public XmlLedgerStore(@Value("${ledger.data-dir}") String directory) {
    this.directory = Path.of(directory).toAbsolutePath().normalize();
    try {
      Files.createDirectories(this.directory);
    } catch (IOException e) {
      throw new StorageException("Cannot create the ledger data directory.", e);
    }
  }

  public static void checkYear(int year) {
    if (year < 2000 || year > 2100)
      throw new IllegalArgumentException("Year must be between 2000 and 2100.");
  }

  public Year read(int year) {
    checkYear(year);
    return locked(() -> materialize(year));
  }

  public List<Integer> years() {
    return locked(
        () -> {
          try (var files = Files.list(directory)) {
            return files
                .map(p -> p.getFileName().toString())
                .filter(n -> n.matches("ledger-\\d{4}\\.xml"))
                .map(n -> Integer.parseInt(n.substring(7, 11)))
                .sorted(Comparator.reverseOrder())
                .toList();
          }
        });
  }

  public Year update(int year, long expectedRevision, UnaryOperator<Year> action) {
    checkYear(year);
    return locked(
        () -> {
          Year previous = materialize(year);
          if (previous.revision() != expectedRevision)
            throw new ConflictException(
                "This year changed in another window. Refresh and try again.");
          Year changed = action.apply(previous);
          Year next =
              new Year(
                  year,
                  previous.currency(),
                  previous.revision() + 1,
                  changed.demo(),
                  carryForward(changed).months(),
                  changed.deletedTransactions());
          writeAtomic(next);
          return next;
        });
  }

  public void seedIfEmpty(Year seed) {
    locked(
        () -> {
          try (var files = Files.list(directory)) {
            if (files.anyMatch(p -> p.getFileName().toString().matches("ledger-\\d{4}\\.xml")))
              return null;
          }
          writeAtomic(seed);
          return null;
        });
  }

  private Path file(int year) {
    return directory.resolve("ledger-" + year + ".xml");
  }

  private <T> T locked(IoSupplier<T> operation) {
    mutex.lock();
    try (var channel = FileChannel.open(directory.resolve(".ledger.lock"), CREATE, WRITE);
        var lock = channel.lock()) {
      return operation.get();
    } catch (IOException e) {
      throw new StorageException("Could not access the ledger. No changes were saved.", e);
    } finally {
      mutex.unlock();
    }
  }

  private Year materialize(int year) throws IOException {
    Year previous = readUnlocked(year);
    Year resolved = carryForward(previous);
    if (resolved.months().equals(previous.months())) return previous;
    Year next =
        new Year(
            year,
            previous.currency(),
            previous.revision() + 1,
            previous.demo(),
            resolved.months(),
            previous.deletedTransactions());
    writeAtomic(next);
    return next;
  }

  private record BudgetSeed(String month, Map<String, BigDecimal> amounts) {}

  private BudgetSeed precedingBudget(int year) throws IOException {
    List<Integer> previousYears;
    if (this instanceof PgLedgerStore)
      previousYears = years().stream().filter(y -> y < year).toList();
    else
      try (var files = Files.list(directory)) {
        previousYears =
            files
                .map(p -> p.getFileName().toString())
                .filter(n -> n.matches("ledger-\\d{4}\\.xml"))
                .map(n -> Integer.parseInt(n.substring(7, 11)))
                .filter(y -> y >= 2000 && y < year)
                .sorted(Comparator.reverseOrder())
                .toList();
      }
    for (int previousYear : previousYears) {
      Year ledger = readUnlocked(previousYear);
      for (int i = 11; i >= 0; i--) {
        Month month = ledger.months().get(i);
        if (month.budgetOrigin() == BudgetOrigin.MANUAL)
          return new BudgetSeed(
              java.time.YearMonth.of(previousYear, month.number()).toString(), month.budgets());
      }
    }
    return null;
  }

  private Year carryForward(Year year) throws IOException {
    var catalog = new com.hisabo.profile.BudgetCategories().read(directory);
    var known =
        catalog.entries().stream()
            .map(com.hisabo.profile.BudgetCategories.Entry::id)
            .collect(java.util.stream.Collectors.toSet());
    BudgetSeed seed = precedingBudget(year.year());
    var months = new ArrayList<Month>();
    for (Month month : year.months()) {
      // Verify references before an automatic write, including references in inherited plans.
      if (!known.containsAll(month.budgets().keySet())
          || month.transactions().stream()
              .anyMatch(t -> t.type() == Type.EXPENSE && !known.contains(t.category()))
          || (seed != null && !known.containsAll(seed.amounts().keySet())))
        throw new StorageException(
            "The budget references missing categories. Restore budget-categories.xml; the ledger is"
                + " preserved.",
            null);
      if (month.budgetOrigin() == BudgetOrigin.MANUAL) {
        seed =
            new BudgetSeed(
                java.time.YearMonth.of(year.year(), month.number()).toString(), month.budgets());
        months.add(month);
      } else if (seed != null) {
        var amounts = new LinkedHashMap<String, BigDecimal>();
        for (var category : catalog.entries())
          if (category.active())
            amounts.put(
                category.id(),
                seed.amounts().getOrDefault(category.id(), BigDecimal.ZERO.setScale(2)));
        // Removing a category must not erase a budget already present in this month.
        // New inherited months omit removed categories; existing copies retain their history.
        if (month.budgetOrigin() == BudgetOrigin.CARRIED)
          for (var category : catalog.entries())
            if (!category.active() && month.budgets().containsKey(category.id()))
              amounts.put(category.id(), month.budgets().get(category.id()));
        months.add(
            new Month(
                month.number(), amounts, month.transactions(), BudgetOrigin.CARRIED, seed.month()));
      } else if (month.budgetOrigin() == BudgetOrigin.CARRIED) {
        throw new StorageException(
            "The original budget plan is missing. Restore its yearly XML file; the ledger is"
                + " preserved.",
            null);
      } else months.add(month);
    }
    return new Year(
        year.year(),
        year.currency(),
        year.revision(),
        year.demo(),
        months,
        year.deletedTransactions());
  }

  protected Year readUnlocked(int year) {
    Path source = file(year);
    if (!Files.exists(source)) return Ledger.empty(year);
    try (InputStream stream = Files.newInputStream(source)) {
      return decode(year, stream);
    } catch (IOException ex) {
      throw new StorageException("Cannot read annual ledger.", ex);
    }
  }

  public static Year decode(int year, InputStream stream) {
    checkYear(year);
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
      factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      factory.setXIncludeAware(false);
      factory.setAttribute("jdk.xml.maxElementDepth", "16");
      factory.setExpandEntityReferences(false);
      Element root = factory.newDocumentBuilder().parse(stream).getDocumentElement();
      if (!root.getTagName().equals("ledger")
          || !Set.of("1", "2", "3").contains(root.getAttribute("schemaVersion"))
          || Integer.parseInt(root.getAttribute("year")) != year
          || !root.getAttribute("currency").equals("USD"))
        throw new IllegalArgumentException("Invalid ledger header");
      long revision = Long.parseLong(root.getAttribute("revision"));
      if (revision < 0 || revision == Long.MAX_VALUE)
        throw new IllegalArgumentException("Invalid revision");
      List<Month> months = new ArrayList<>();
      List<Transaction> deleted = new ArrayList<>();
      Set<Integer> seenMonths = new HashSet<>();
      Set<UUID> ids = new HashSet<>();
      for (Element month : children(root, "month")) {
        int number = Integer.parseInt(month.getAttribute("number"));
        if (number < 1 || number > 12 || !seenMonths.add(number))
          throw new IllegalArgumentException("Invalid month");
        Map<String, BigDecimal> budgets = new LinkedHashMap<>();
        for (Element budget : children(single(month, "budgets"), "budget")) {
          String category = budget.getAttribute("category");
          if (!com.hisabo.profile.BudgetCategories.isExpenseId(category)
              || budgets.put(category, budgetAmount(budget.getAttribute("amount"))) != null)
            throw new IllegalArgumentException("Invalid budget category");
        }
        if (root.getAttribute("schemaVersion").equals("1")
            && !budgets.keySet().equals(com.hisabo.profile.BudgetCategories.defaultIds()))
          throw new IllegalArgumentException("Missing expense budgets");
        List<Transaction> transactions = new ArrayList<>();
        for (Element tx : children(single(month, "transactions"), "transaction")) {
          UUID id = UUID.fromString(tx.getAttribute("id"));
          Type type = Type.valueOf(tx.getAttribute("type"));
          BigDecimal transactionAmount = decimal(tx.getAttribute("amount"));
          com.hisabo.domain.Ledger.validateTransactionAmount(type, transactionAmount);
          String category = tx.getAttribute("category");
          LocalDate date = LocalDate.parse(tx.getAttribute("date"));
          String description = single(tx, "description").getTextContent();
          if (!ids.add(id)
              || !com.hisabo.profile.BudgetCategories.matchesType(category, type)
              || date.getYear() != year
              || date.getMonthValue() != number
              || description.isBlank()
              || description.length() > 120)
            throw new IllegalArgumentException("Invalid transaction");
          (Boolean.parseBoolean(tx.getAttribute("deleted")) ? deleted : transactions)
              .add(
                  new Transaction(
                      id,
                      type,
                      description,
                      transactionAmount.setScale(2),
                      category,
                      Account.valueOf(tx.getAttribute("account")),
                      date,
                      Instant.parse(tx.getAttribute("createdAt")),
                      Instant.parse(tx.getAttribute("updatedAt")),
                      children(tx, "notes").stream()
                          .findFirst()
                          .map(Element::getTextContent)
                          .orElse(""),
                      tx.getAttribute("tags"),
                      Boolean.parseBoolean(tx.getAttribute("reviewed"))));
        }
        String originText = month.getAttribute("budgetOrigin");
        BudgetOrigin origin =
            originText.isEmpty()
                ? (budgets.values().stream().anyMatch(v -> v.signum() != 0)
                    ? BudgetOrigin.MANUAL
                    : BudgetOrigin.UNSET)
                : BudgetOrigin.valueOf(originText);
        if (root.getAttribute("schemaVersion").equals("3") && originText.isEmpty())
          throw new IllegalArgumentException("Missing budget origin");
        String budgetSource =
            month.hasAttribute("budgetSource") ? month.getAttribute("budgetSource") : null;
        if (origin == BudgetOrigin.CARRIED) {
          var sourceMonth = java.time.YearMonth.parse(budgetSource);
          if (sourceMonth.getYear() < 2000
              || !sourceMonth.isBefore(java.time.YearMonth.of(year, number)))
            throw new IllegalArgumentException("Invalid budget source");
        } else if (budgetSource != null)
          throw new IllegalArgumentException("Unexpected budget source");
        months.add(new Month(number, budgets, transactions, origin, budgetSource));
      }
      if (months.size() != 12) throw new IllegalArgumentException("Expected twelve months");
      months.sort(Comparator.comparingInt(Month::number));
      return new Year(
          year, "USD", revision, Boolean.parseBoolean(root.getAttribute("demo")), months, deleted);
    } catch (Exception e) {
      throw new StorageException(
          "The XML for "
              + year
              + " could not be read. The original file is preserved; check it or restore its .bak"
              + " backup.",
          e);
    }
  }

  private static BigDecimal decimal(String value) {
    if (!value.matches("-?[0-9]{1,8}(\\.[0-9]{1,2})?"))
      throw new IllegalArgumentException("Invalid amount");
    return new BigDecimal(value);
  }

  private static BigDecimal budgetAmount(String value) {
    BigDecimal n = decimal(value);
    if (n.scale() > 2
        || n.compareTo(BigDecimal.ZERO) < 0
        || n.compareTo(new BigDecimal("10000000")) > 0)
      throw new IllegalArgumentException("Invalid amount");
    return n.setScale(2);
  }

  public static byte[] encode(Year year) {
    try {
      var document = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
      Element root = document.createElement("ledger");
      document.appendChild(root);
      attrs(
          root,
          Map.of(
              "schemaVersion",
              "3",
              "year",
              Integer.toString(year.year()),
              "currency",
              year.currency(),
              "revision",
              Long.toString(year.revision()),
              "demo",
              Boolean.toString(year.demo())));
      for (Month month : year.months()) {
        Element node = append(document, root, "month");
        attrs(
            node,
            Map.of(
                "number",
                Integer.toString(month.number()),
                "name",
                java.time.Month.of(month.number()).name()));
        node.setAttribute("budgetOrigin", month.budgetOrigin().name());
        if (month.budgetSource() != null) node.setAttribute("budgetSource", month.budgetSource());
        Element budgets = append(document, node, "budgets");
        for (var budget : month.budgets().entrySet()) {
          Element b = append(document, budgets, "budget");
          attrs(
              b,
              Map.of(
                  "category",
                  budget.getKey(),
                  "amount",
                  budget.getValue().setScale(2).toPlainString()));
        }
        Element transactions = append(document, node, "transactions");
        List<Transaction> stored = new ArrayList<>(month.transactions());
        var deleted =
            year.deletedTransactions().stream()
                .filter(tx -> tx.date().getMonthValue() == month.number())
                .toList();
        stored.addAll(deleted);
        Set<UUID> deletedIds = new HashSet<>();
        deleted.forEach(tx -> deletedIds.add(tx.id()));
        for (Transaction tx : stored) {
          Element t = append(document, transactions, "transaction");
          attrs(
              t,
              Map.of(
                  "id",
                  tx.id().toString(),
                  "type",
                  tx.type().name(),
                  "amount",
                  tx.amount().setScale(2).toPlainString(),
                  "category",
                  tx.category(),
                  "account",
                  tx.account().name(),
                  "date",
                  tx.date().toString(),
                  "createdAt",
                  tx.createdAt().toString(),
                  "updatedAt",
                  tx.updatedAt().toString()));
          append(document, t, "description").setTextContent(tx.description());
          if (!tx.notes().isBlank()) append(document, t, "notes").setTextContent(tx.notes());
          if (!tx.tags().isBlank()) t.setAttribute("tags", tx.tags());
          if (tx.reviewed()) t.setAttribute("reviewed", "true");
          if (deletedIds.contains(tx.id())) t.setAttribute("deleted", "true");
        }
      }
      TransformerFactory factory = TransformerFactory.newInstance();
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
      Transformer transformer = factory.newTransformer();
      transformer.setOutputProperty(OutputKeys.INDENT, "yes");
      transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
      transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2");
      var out = new ByteArrayOutputStream();
      transformer.transform(new DOMSource(document), new StreamResult(out));
      return out.toByteArray();
    } catch (Exception e) {
      throw new StorageException("Cannot generate XML.", e);
    }
  }

  public Year restoreEmpty(Year source) {
    checkYear(source.year());
    return locked(
        () -> {
          var current = readUnlocked(source.year());
          if (current.revision() != 0
              || !current.deletedTransactions().isEmpty()
              || current.months().stream()
                  .anyMatch(
                      m -> !m.transactions().isEmpty() || m.budgetOrigin() != BudgetOrigin.UNSET))
            throw new ConflictException(
                "This year already contains data. Restore into a new profile.");
          var resolved = carryForward(source);
          var restored =
              new Year(
                  source.year(),
                  "USD",
                  Math.max(1L, source.revision()),
                  source.demo(),
                  resolved.months(),
                  source.deletedTransactions());
          writeAtomic(restored);
          return restored;
        });
  }

  protected void writeAtomic(Year year) throws IOException {
    Path temp = Files.createTempFile(directory, ".ledger-", ".tmp");
    try {
      Files.write(temp, encode(year));
      try (var channel = FileChannel.open(temp, WRITE)) {
        channel.force(true);
      }
      Path target = file(year.year());
      if (Files.exists(target))
        Files.copy(
            target,
            directory.resolve(target.getFileName() + ".bak"),
            StandardCopyOption.REPLACE_EXISTING);
      // Refuse the save if this filesystem cannot atomically replace the XML file.
      Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException e) {
      throw e;
    } catch (Exception e) {
      throw new StorageException("Could not serialize the ledger. No changes were saved.", e);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  private static void attrs(Element node, Map<String, String> attrs) {
    attrs.forEach(node::setAttribute);
  }

  private static Element append(Document doc, Element parent, String name) {
    Element child = doc.createElement(name);
    parent.appendChild(child);
    return child;
  }

  private static List<Element> children(Element parent, String name) {
    List<Element> result = new ArrayList<>();
    for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling())
      if (n instanceof Element e && e.getTagName().equals(name)) result.add(e);
    return result;
  }

  private static Element single(Element parent, String name) {
    var nodes = children(parent, name);
    if (nodes.size() != 1) throw new IllegalArgumentException("Expected " + name);
    return nodes.getFirst();
  }

  @FunctionalInterface
  private interface IoSupplier<T> {
    T get() throws IOException;
  }

  public static class StorageException extends RuntimeException {
    public StorageException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  public static class ConflictException extends RuntimeException {
    public ConflictException(String message) {
      super(message);
    }
  }
}
