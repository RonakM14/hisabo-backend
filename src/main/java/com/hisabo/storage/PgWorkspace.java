package com.hisabo.storage;

import com.hisabo.storage.XmlLedgerStore.StorageException;
import java.io.IOException;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;

/** Request scoped. Serialize compound profile/ledger changes per signed-in account. */
public final class PgWorkspace {
  private final DataSource source;
  private final String issuer, subject;
  private Connection connection;

  public PgWorkspace(DataSource source, String issuer, String subject) {
    this.source = source;
    this.issuer = issuer;
    this.subject = subject;
  }

  public interface Work<T> {
    T run() throws IOException;
  }

  private static boolean metadata(String path) {
    return path.matches(
        "(profiles|deleted-profiles)\\.properties|(profiles/[a-f0-9-]{36}/)?(budget-categories\\.xml|mortgage\\.xml|planning\\.json|merchant-settings\\.json)");
  }

  public <T> T execute(Path root, Work<T> action) {
    try (var db = source.getConnection()) {
      connection = db;
      db.setAutoCommit(false);
      try {
        // The user upsert holds a row lock until commit, including first login.
        try (var s =
            db.prepareStatement(
                "SELECT"
                    + " set_config('hisabo.actor',hisabo.resolve_user(?,?)::text,true),row_security_active('hisabo.transactions')")) {
          s.setString(1, issuer);
          s.setString(2, subject);
          try (var rs = s.executeQuery()) {
            if (!rs.next() || !rs.getBoolean(2))
              throw new SQLException("Restricted login required");
          }
        }
        Map<String, byte[]> initial = new HashMap<>();
        query(
            "SELECT path,payload FROM hisabo.documents",
            rs -> initial.put(rs.getString(1), rs.getBytes(2)));
        for (var entry : initial.entrySet()) {
          if (!metadata(entry.getKey())) throw new IOException("Invalid document");
          var file = root.resolve(entry.getKey());
          Files.createDirectories(file.getParent());
          Files.write(file, entry.getValue());
        }
        T result = action.run();
        try (var files = Files.walk(root)) {
          for (var file : files.filter(Files::isRegularFile).toList()) {
            String key = root.relativize(file).toString().replace(java.io.File.separatorChar, '/');
            if (!metadata(key)) continue;
            byte[] value = Files.readAllBytes(file);
            if (!Arrays.equals(initial.get(key), value))
              update(
                  "INSERT INTO hisabo.documents(path,payload) VALUES (?,?) ON"
                      + " CONFLICT(owner_id,path) DO UPDATE SET payload=excluded.payload",
                  key,
                  value);
          }
        }
        db.commit();
        return result;
      } catch (Exception e) {
        db.rollback();
        if (e instanceof RuntimeException runtime) throw runtime;
        throw new StorageException("Workspace operation failed.", e);
      } finally {
        connection = null;
      }
    } catch (SQLException e) {
      throw new StorageException("Database unavailable.", e);
    }
  }

  interface Row {
    void accept(ResultSet rs) throws SQLException;
  }

  void query(String sql, Row row, Object... values) {
    try (var s = connection.prepareStatement(sql)) {
      for (int i = 0; i < values.length; i++) s.setObject(i + 1, values[i]);
      if (row == null) s.executeUpdate();
      else
        try (var rs = s.executeQuery()) {
          while (rs.next()) row.accept(rs);
        }
    } catch (SQLException e) {
      throw new StorageException("Ledger query failed.", e);
    }
  }

  void update(String sql, Object... values) {
    query(sql, null, values);
  }
}
