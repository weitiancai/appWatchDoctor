package com.appwatchdoctor.web;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.appwatchdoctor.domain.Settings;
import com.appwatchdoctor.repo.Db;
import com.appwatchdoctor.service.IngestService;
import com.appwatchdoctor.service.XmlImportService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Public ingest endpoints used by iPhone side collectors (Health Auto Export, Shortcuts, curl) and
 * the export.xml uploader. Auth: X-API-Key header, "Authorization: Bearer <ingestKey>" or ?key=.
 */
@RestController
@RequestMapping("/api/v1")
public class IngestController {

    private static final Logger log = LoggerFactory.getLogger(IngestController.class);

    private final Db db;
    private final IngestService ingestService;
    private final XmlImportService xmlImportService;
    private final ObjectMapper mapper;

    public IngestController(Db db, IngestService ingestService, XmlImportService xmlImportService, ObjectMapper mapper) {
        this.db = db;
        this.ingestService = ingestService;
        this.xmlImportService = xmlImportService;
        this.mapper = mapper;
    }

    @GetMapping("/ping")
    public Map<String, Object> ping() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("service", "appwatchdoctor");
        out.put("time", LocalDateTime.now().toString());
        return out;
    }

    @PostMapping(value = "/ingest", consumes = {"application/json", "application/*+json", "text/plain"})
    public ResponseEntity<?> ingest(@RequestBody String body,
                                    @RequestHeader(value = "X-API-Key", required = false) String headerKey,
                                    @RequestHeader(value = "automation-name", required = false) String automationName,
                                    @RequestHeader(value = "automation-aggregation", required = false) String aggregation,
                                    @RequestParam(value = "key", required = false) String queryKey,
                                    @RequestParam(value = "test", required = false, defaultValue = "false") boolean test,
                                    HttpServletRequest request) {
        Long userId = db.firstUserId();
        if (userId == null) return ResponseEntity.status(503).body(Map.of("error", "no user initialized"));
        if (!authorized(userId, headerKey, queryKey, request)) {
            return ResponseEntity.status(401).body(Map.of("error", "invalid api key"));
        }
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", "invalid json: " + e.getMessage()));
        }
        try {
            String client = automationName != null && !automationName.isBlank() ? "hae:" + automationName : "hae";
            IngestService.IngestResult r = ingestService.ingest(userId, root, client, test);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("samples", r.samples());
            out.put("workouts", r.workouts());
            out.put("sleep", r.sleep());
            out.put("ecg", r.ecg());
            out.put("dates", r.dates());
            return ResponseEntity.ok(out);
        } catch (Exception e) {
            log.error("ingest failed", e);
            db.insertIngestLog(userId, "hae", 0, 0, 0, 0, "error", String.valueOf(e.getMessage()).substring(0, Math.min(400, String.valueOf(e.getMessage()).length())));
            return ResponseEntity.status(500).body(Map.of("error", "ingest failed: " + e.getMessage()));
        }
    }

    @PostMapping("/ingest/xml")
    public ResponseEntity<?> ingestXml(@RequestParam("file") MultipartFile file,
                                       @RequestHeader(value = "X-API-Key", required = false) String headerKey,
                                       @RequestParam(value = "key", required = false) String queryKey,
                                       HttpServletRequest request) {
        Long userId = db.firstUserId();
        if (userId == null) return ResponseEntity.status(503).body(Map.of("error", "no user initialized"));
        if (!authorized(userId, headerKey, queryKey, request)) {
            return ResponseEntity.status(401).body(Map.of("error", "invalid api key"));
        }
        if (file == null || file.isEmpty()) return ResponseEntity.badRequest().body(Map.of("error", "empty file"));
        try (var in = file.getInputStream()) {
            Map<String, Object> r = xmlImportService.importXml(userId, in);
            return ResponseEntity.ok(r);
        } catch (Exception e) {
            log.error("xml import failed", e);
            return ResponseEntity.status(500).body(Map.of("error", "xml import failed: " + e.getMessage()));
        }
    }

    private boolean authorized(long userId, String headerKey, String queryKey, HttpServletRequest request) {
        Settings s = db.loadSettings(userId);
        String expected = s.ingestKey == null ? "" : s.ingestKey;
        if (expected.isBlank()) return false;
        if (headerKey != null && expected.equals(headerKey.trim())) return true;
        if (queryKey != null && expected.equals(queryKey.trim())) return true;
        String auth = request.getHeader("Authorization");
        if (auth != null && auth.startsWith("Bearer ")) {
            String t = auth.substring(7).trim();
            if (expected.equals(t)) return true;
        }
        return false;
    }
}
