package com.appwatchdoctor.config;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import com.appwatchdoctor.domain.Settings;
import com.appwatchdoctor.repo.Db;

/** Creates the single admin account, profile and default settings on first boot. */
@Component
public class DataInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

    private final Db db;
    private final AppProperties props;
    private final PasswordEncoder encoder;

    public DataInitializer(Db db, AppProperties props, PasswordEncoder encoder) {
        this.db = db;
        this.props = props;
        this.encoder = encoder;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (db.countUsers() == 0) {
            long userId = db.insertUser(props.getAdminUsername(), encoder.encode(props.getAdminPassword()));
            db.upsertProfile(userId, "Wei", "male", LocalDate.of(1997, 12, 4), 175.0);
            Settings s = new Settings();
            s.ingestKey = (props.getIngestKey() != null && !props.getIngestKey().isBlank()) ? props.getIngestKey() : randomKey();
            s.push.barkBaseUrl = System.getenv().getOrDefault("BARK_BASE_URL", "");
            String llmKey = System.getenv("LLM_API_KEY");
            if (llmKey != null && !llmKey.isBlank()) s.llm.apiKey = llmKey;
            db.saveSettings(userId, s);
            log.info("Initialized account '{}' with a fresh ingest key", props.getAdminUsername());
        } else {
            // make sure a profile row exists
            for (Long id : db.userIds()) {
                Map<String, Object> p = db.getProfile(id);
                if (p == null || p.isEmpty()) {
                    db.upsertProfile(id, null, null, null, null);
                }
                Settings s = db.loadSettings(id);
                if (s.ingestKey == null || s.ingestKey.isBlank()) {
                    s.ingestKey = (props.getIngestKey() != null && !props.getIngestKey().isBlank()) ? props.getIngestKey() : randomKey();
                    db.saveSettings(id, s);
                }
            }
        }
    }

    public static String randomKey() {
        byte[] buf = new byte[18];
        new SecureRandom().nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }
}
