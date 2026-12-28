package com.appwatchdoctor.web;

import java.time.LocalDate;
import java.time.Period;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.appwatchdoctor.config.JwtService;
import com.appwatchdoctor.repo.Db;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final Db db;
    private final PasswordEncoder encoder;
    private final JwtService jwtService;

    public AuthController(Db db, PasswordEncoder encoder, JwtService jwtService) {
        this.db = db;
        this.encoder = encoder;
        this.jwtService = jwtService;
    }

    public record LoginRequest(String username, String password) {}

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest req) {
        if (req == null || req.username() == null || req.password() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "请输入用户名和密码"));
        }
        Map<String, Object> user = db.findUserByUsername(req.username().trim()).map(Json::row).orElse(null);
        if (user == null || !encoder.matches(req.password(), String.valueOf(user.get("password_hash")))) {
            return ResponseEntity.status(401).body(Map.of("error", "用户名或密码错误"));
        }
        long id = ((Number) user.get("id")).longValue();
        String token = jwtService.issue(id, String.valueOf(user.get("username")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", token);
        out.put("userId", id);
        out.put("username", user.get("username"));
        out.put("expiresInDays", 30);
        return ResponseEntity.ok(out);
    }

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal Long userId) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> user = db.findUserById(userId).map(Json::row).orElse(Map.of());
        out.put("id", userId);
        out.put("username", user.get("username"));
        out.put("profile", profileView(userId));
        return out;
    }

    public record PasswordRequest(String oldPassword, String newPassword) {}

    @PostMapping("/password")
    public ResponseEntity<?> changePassword(@AuthenticationPrincipal Long userId, @RequestBody PasswordRequest req) {
        if (req == null || req.newPassword() == null || req.newPassword().length() < 6) {
            return ResponseEntity.badRequest().body(Map.of("error", "新密码至少 6 位"));
        }
        Map<String, Object> user = db.findUserById(userId).map(Json::row).orElse(null);
        if (user == null || !encoder.matches(req.oldPassword() == null ? "" : req.oldPassword(), String.valueOf(user.get("password_hash")))) {
            return ResponseEntity.badRequest().body(Map.of("error", "原密码不正确"));
        }
        db.updatePassword(userId, encoder.encode(req.newPassword()));
        return ResponseEntity.ok(Map.of("ok", true));
    }

    private Map<String, Object> profileView(long userId) {
        Map<String, Object> p = Json.row(db.getProfile(userId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("displayName", p.get("display_name"));
        out.put("gender", p.get("gender"));
        out.put("birthDate", p.get("birth_date"));
        out.put("heightCm", p.get("height_cm"));
        Object birth = p.get("birth_date");
        if (birth != null) {
            try {
                out.put("age", Period.between(LocalDate.parse(String.valueOf(birth).substring(0, 10)), LocalDate.now()).getYears());
            } catch (Exception ignore) {
            }
        }
        return out;
    }
}
