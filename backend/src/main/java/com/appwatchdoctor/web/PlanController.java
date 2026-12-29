package com.appwatchdoctor.web;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.appwatchdoctor.service.WaistPlanService;

/**
 * Public (no-login) waist-plan endpoints. Authorisation is a daily HMAC-signed token carried in the
 * Bark push link (?k=...). Tokens are valid for the day they were issued plus one day of grace.
 */
@RestController
public class PlanController {

    private final WaistPlanService planService;

    public PlanController(WaistPlanService planService) {
        this.planService = planService;
    }

    private Object[] checkToken(String k) {
        if (k == null || k.isBlank()) {
            return new Object[]{null, ResponseEntity.status(403).body(Map.of("error", "缺少访问令牌（k）"))};
        }
        long[] tok = planService.verify(k);
        if (tok == null) {
            return new Object[]{null, ResponseEntity.status(403).body(Map.of("error", "链接无效或已损坏"))};
        }
        LocalDate issued = LocalDate.ofEpochDay(tok[1]);
        long drift = Math.abs(ChronoUnit.DAYS.between(issued, LocalDate.now()));
        if (drift > 1) {
            return new Object[]{null, ResponseEntity.status(403).body(Map.of("error", "该链接对应的每日令牌已过期，请使用今天的最新推送（或登录网页后进入「瘦腰计划」）"))};
        }
        return new Object[]{tok[0], null};
    }

    @GetMapping("/api/public/plan")
    @SuppressWarnings("unchecked")
    public ResponseEntity<?> plan(@RequestParam("k") String k) {
        Object[] chk = checkToken(k);
        if (chk[1] != null) return (ResponseEntity<?>) chk[1];
        long userId = (Long) chk[0];
        LocalDate today = LocalDate.now();
        Map<String, Object> out = new LinkedHashMap<>(planService.buildPlan(userId, today));
        out.put("serverToday", today.toString());
        out.put("publicView", true);
        return ResponseEntity.ok(out);
    }

    @PostMapping("/api/public/plan/complete")
    @SuppressWarnings("unchecked")
    public ResponseEntity<?> complete(@RequestBody Map<String, Object> body) {
        Object[] chk = checkToken(str(body.get("k")));
        if (chk[1] != null) return (ResponseEntity<?>) chk[1];
        long userId = (Long) chk[0];
        String taskKey = str(body.get("taskKey"));
        boolean done = Boolean.TRUE.equals(body.get("done")) || "true".equalsIgnoreCase(str(body.get("done")));
        try {
            Map<String, Object> progress = planService.completeTask(userId, LocalDate.now(), taskKey, done);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("taskKey", taskKey);
            out.put("done", done);
            out.put("progress", progress);
            return ResponseEntity.ok(out);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    @PostMapping("/api/public/plan/waist")
    @SuppressWarnings("unchecked")
    public ResponseEntity<?> waist(@RequestBody Map<String, Object> body) {
        Object[] chk = checkToken(str(body.get("k")));
        if (chk[1] != null) return (ResponseEntity<?>) chk[1];
        long userId = (Long) chk[0];
        Object v = body.get("value");
        double value;
        try {
            value = v instanceof Number n ? n.doubleValue() : Double.parseDouble(str(v));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", "请输入腰围数值（cm）"));
        }
        try {
            Map<String, Object> waist = planService.recordWaist(userId, LocalDate.now(), value);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("waist", waist);
            return ResponseEntity.ok(out);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
