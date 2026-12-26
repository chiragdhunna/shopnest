package dev.shopnest.refund;

import dev.shopnest.common.Hashes;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Loads the active policy release and refuses to serve one whose signature does not verify. */
@Component
@Profile("api | worker | migrate")
public class PolicyRegistry {
  private static final String TERMS =
      "SELECT version, direct_paise, cap_paise, two_vote_paise, window_seconds, return_days, signature FROM policy_bundle ";

  private final JdbcClient db;
  private final String signingKey;

  public PolicyRegistry(JdbcClient db, @Value("${shopnest.policy-signing-key}") String signingKey) {
    if (signingKey.isBlank()) {
      throw new IllegalStateException("SHOPNEST_POLICY_SIGNING_KEY is not set");
    }
    this.db = db;
    this.signingKey = signingKey;
  }

  public record Section(String bundleVersion, String topic, String locale, String sectionRef, String title, String excerpt) {}

  public static class UntrustedPolicy extends RuntimeException {
    UntrustedPolicy(String message) {
      super(message);
    }
  }

  public PolicyTerms active() {
    PolicyTerms terms =
        db.sql(TERMS + "WHERE state = 'ACTIVE'").query(PolicyTerms.class).optional()
            .orElseThrow(() -> new UntrustedPolicy("no active policy release"));
    if (!Hashes.same(sign(terms), terms.signature())) {
      throw new UntrustedPolicy("policy " + terms.version() + " signature does not verify");
    }
    return terms;
  }

  public PolicyTerms find(String version) {
    return db.sql(TERMS + "WHERE version = ?").param(version).query(PolicyTerms.class).single();
  }

  /** Covers every limit and every customer-facing sentence, so neither can change on its own. */
  public String sign(PolicyTerms t) {
    StringBuilder text = new StringBuilder();
    text.append(String.join("|", t.version(), "" + t.directPaise(), "" + t.capPaise(), "" + t.twoVotePaise(),
        "" + t.windowSeconds(), "" + t.returnDays()));
    for (Section s : sections(t.version())) {
      text.append('\n').append(Hashes.sha256(
          String.join("\u001f", s.topic(), s.locale(), s.sectionRef(), s.title(), s.excerpt())));
    }
    return Hashes.hmacSha256(signingKey, text.toString());
  }

  private List<Section> sections(String version) {
    return db.sql(
            "SELECT bundle_version, topic, locale, section_ref, title, excerpt FROM policy_section"
                + " WHERE bundle_version = ? ORDER BY topic COLLATE \"C\", locale COLLATE \"C\"")
        .param(version).query(Section.class).list();
  }

  /** The approved excerpt from the active release. */
  public Optional<Section> section(String topic, String locale) {
    PolicyTerms terms = active();
    return sections(terms.version()).stream()
        .filter(s -> s.topic().equals(topic) && s.locale().equals(locale))
        .findFirst();
  }
}
