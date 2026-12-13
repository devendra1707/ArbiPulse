package com.sharkdelta.scanner.service;

import com.sharkdelta.scanner.config.JwtAuthenticationFilter;
import com.sharkdelta.scanner.config.ScannerProperties;
import com.sharkdelta.scanner.entity.BotUser;
import com.sharkdelta.scanner.entity.SecurityAuditLog;
import com.sharkdelta.scanner.repository.BotUserRepository;
import com.sharkdelta.scanner.repository.SecurityAuditLogRepository;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class BotAuthService {

    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final long LOCK_DURATION_MS = 5 * 60 * 1000L;
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern MOBILE_PATTERN = Pattern.compile("^[0-9]{10,15}$");
    private static final DateTimeFormatter TS_FMT =
            DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm:ss a 'IST'", Locale.ENGLISH);

    private final BotUserRepository userRepo;
    private final SecurityAuditLogRepository auditRepo;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final MarketScannerService scannerService;
    private final ScannerProperties properties;

    public BotAuthService(
            BotUserRepository userRepo,
            SecurityAuditLogRepository auditRepo,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            MarketScannerService scannerService,
            ScannerProperties properties
    ) {
        this.userRepo = userRepo;
        this.auditRepo = auditRepo;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.scannerService = scannerService;
        this.properties = properties;
    }

    @PostConstruct
    public void seedDefaultOperator() {
        var botCfg = properties.tradingBot();
        String adminUser = (botCfg != null && botCfg.adminUsername() != null && !botCfg.adminUsername().isBlank())
                ? botCfg.adminUsername().trim() : "admin";
        String adminEmail = (botCfg != null && botCfg.adminEmail() != null && !botCfg.adminEmail().isBlank())
                ? botCfg.adminEmail().trim() : "admin@arbipulse.in";
        String adminMobile = (botCfg != null && botCfg.adminMobile() != null && !botCfg.adminMobile().isBlank())
                ? botCfg.adminMobile().trim() : "9999999999";
        String adminPass = (botCfg != null && botCfg.adminPassword() != null && !botCfg.adminPassword().isBlank())
                ? botCfg.adminPassword() : "ArbiPulse@2026";

        if (userRepo.findByUsernameIgnoreCase(adminUser).isEmpty()) {
            userRepo.save(new BotUser("ArbiPulse Admin", adminUser, adminEmail, adminMobile,
                    passwordEncoder.encode(adminPass), "OPERATOR", nowIst()));
        }
    }

    public record AuthResult(boolean success, String username, String email, String mobileNumber, String token, String message) {}

    public AuthResult register(
            String name,
            String username,
            String email,
            String mobileNumber,
            String password,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        String cleanUser = username != null ? username.trim() : "";
        String cleanName = (name != null && !name.trim().isEmpty()) ? name.trim() : cleanUser;
        String cleanEmail = email != null ? email.trim().toLowerCase(Locale.ROOT) : "";
        String cleanMobile = mobileNumber != null ? mobileNumber.trim() : "";

        if (cleanName.length() < 2 || cleanName.length() > 100) {
            return new AuthResult(false, null, null, null, null, "Name must be between 2 and 100 characters");
        }
        if (cleanUser.length() < 3 || !cleanUser.matches("^[a-zA-Z0-9_]+$")) {
            return new AuthResult(false, null, null, null, null, "Username must be >= 3 chars (letters, numbers, underscore only)");
        }
        if (!EMAIL_PATTERN.matcher(cleanEmail).matches()) {
            return new AuthResult(false, null, null, null, null, "Valid email address is required");
        }
        if (!cleanMobile.matches("^[6-9][0-9]{9}$")) {
            return new AuthResult(false, null, null, null, null, "Enter a valid 10-digit Indian mobile number (no more than 10 digits)");
        }
        if (password == null || password.length() < 8) {
            return new AuthResult(false, null, null, null, null, "Password must be at least 8 characters");
        }
        if (userRepo.findByUsernameIgnoreCase(cleanUser).isPresent()) {
            return new AuthResult(false, null, null, null, null, "Username already exists");
        }
        if (userRepo.findByEmailIgnoreCase(cleanEmail).isPresent()) {
            return new AuthResult(false, null, null, null, null, "Email already registered");
        }
        if (userRepo.findByMobileNumber(cleanMobile).isPresent()) {
            return new AuthResult(false, null, null, null, null, "Mobile number already registered");
        }

        BotUser created = userRepo.save(new BotUser(
                cleanName, cleanUser, cleanEmail, cleanMobile,
                passwordEncoder.encode(password), "OPERATOR", nowIst()
        ));
        String jwt = jwtService.generateToken(created);
        setJwtCookie(response, jwt, jwtService.getExpirationSeconds());
        logAudit(created.getUsername(), "ACCOUNT_CREATED", request,
                "Registered operator account (" + cleanEmail + ", " + cleanMobile + ")");

        return new AuthResult(true, created.getUsername(), created.getEmail(), created.getMobileNumber(),
                jwt, "Account created & logged in as " + created.getUsername());
    }

    public AuthResult login(
            String identifier,
            String password,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        String cleanId = identifier != null ? identifier.trim() : "";
        if (cleanId.isEmpty() || password == null || password.isEmpty()) {
            logAudit(cleanId.isEmpty() ? "unknown" : cleanId, "LOGIN_FAILED", request, "Empty identifier or password");
            return new AuthResult(false, null, null, null, null, "Username / Email / Mobile and password are required");
        }

        String normalizedMobile = cleanId.replaceAll("[^0-9]", "");
        var userOpt = userRepo.findByUsernameIgnoreCaseOrEmailIgnoreCaseOrMobileNumber(
                cleanId, cleanId, normalizedMobile.isEmpty() ? cleanId : normalizedMobile
        );
        if (userOpt.isEmpty()) {
            logAudit(cleanId, "LOGIN_FAILED", request, "No account found for identifier: " + cleanId);
            return new AuthResult(false, null, null, null, null, "Invalid credentials");
        }

        BotUser user = userOpt.get();
        long now = System.currentTimeMillis();
        if (user.getLockedUntilEpochMs() > now) {
            long secsLeft = Math.max(1, (user.getLockedUntilEpochMs() - now) / 1000L);
            logAudit(user.getUsername(), "LOGIN_LOCKED", request, "Account locked for " + secsLeft + "s");
            return new AuthResult(false, null, null, null, null, "Account temporarily locked. Try again in " + secsLeft + "s");
        }

        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            int attempts = user.getFailedAttempts() + 1;
            user.setFailedAttempts(attempts);
            if (attempts >= MAX_FAILED_ATTEMPTS) {
                user.setLockedUntilEpochMs(now + LOCK_DURATION_MS);
                user.setFailedAttempts(0);
                userRepo.save(user);
                logAudit(user.getUsername(), "LOGIN_LOCKED", request, "Locked 5m after " + MAX_FAILED_ATTEMPTS + " failed attempts");
                return new AuthResult(false, null, null, null, null, "Too many failed attempts. Locked for 5 minutes.");
            }
            userRepo.save(user);
            logAudit(user.getUsername(), "LOGIN_FAILED", request, "Invalid password via " + cleanId + " (attempt " + attempts + "/" + MAX_FAILED_ATTEMPTS + ")");
            return new AuthResult(false, null, null, null, null, "Invalid credentials");
        }

        user.setFailedAttempts(0);
        user.setLockedUntilEpochMs(0L);
        userRepo.save(user);

        String jwt = jwtService.generateToken(user);
        setJwtCookie(response, jwt, jwtService.getExpirationSeconds());

        logAudit(user.getUsername(), "LOGIN_SUCCESS", request, "JWT issued via identifier: " + cleanId);
        return new AuthResult(true, user.getUsername(), user.getEmail(), user.getMobileNumber(),
                jwt, "Logged in as " + user.getUsername());
    }

    public void logout(HttpServletRequest request, HttpServletResponse response) {
        String username = currentUsername();
        String token = JwtAuthenticationFilter.resolveToken(request);
        if (token != null) {
            jwtService.revokeToken(token);
        }
        setJwtCookie(response, "", 0);
        SecurityContextHolder.clearContext();
        logAudit(username, "LOGOUT", request, "JWT revoked & operator logged out");
    }

    private void setJwtCookie(HttpServletResponse response, String token, long maxAgeSec) {
        if (response == null) return;
        ResponseCookie cookie = ResponseCookie.from(JwtAuthenticationFilter.JWT_COOKIE_NAME, token)
                .httpOnly(true)
                .path("/")
                .maxAge(maxAgeSec)
                .sameSite("Lax")
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public String currentUsername() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            return "anonymous";
        }
        return auth.getName();
    }

    public boolean isAuthenticated() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal());
    }

    public Map<String, Object> getAuthStatus() {
        boolean authed = isAuthenticated();
        return Map.of(
                "authenticated", authed,
                "username", authed ? currentUsername() : ""
        );
    }

    public void logAction(String eventType, HttpServletRequest request, String details) {
        logAudit(currentUsername(), eventType, request, details);
    }

    public List<SecurityAuditLog> getRecentAuditLogsForUser(String username) {
        return auditRepo.findTop50ByUsernameIgnoreCaseOrderByCreatedEpochMsDesc(username);
    }

    public List<SecurityAuditLog> filterAuditLogsForUser(String username, String eventType, String ipAddress) {
        return auditRepo.findTop50ByUsernameIgnoreCaseOrderByCreatedEpochMsDesc(username).stream()
                .filter(l -> eventType == null || eventType.isBlank() || l.getEventType().equalsIgnoreCase(eventType.trim()))
                .filter(l -> ipAddress == null || ipAddress.isBlank() || l.getIpAddress().contains(ipAddress.trim()))
                .toList();
    }

    private void logAudit(String username, String eventType, HttpServletRequest request, String details) {
        String ip = extractClientIp(request);
        String location = resolveLocation(ip, request);
        String ua = request != null ? truncate(request.getHeader("User-Agent"), 190) : "system";
        auditRepo.save(new SecurityAuditLog(
                truncate(username, 64),
                eventType,
                truncate(ip, 64),
                truncate(location, 120),
                ua == null ? "unknown" : ua,
                truncate(details, 390),
                nowIst(),
                System.currentTimeMillis()
        ));
    }

    private String resolveLocation(String ip, HttpServletRequest request) {
        if (request != null) {
            String country = request.getHeader("CF-IPCountry");
            String city = request.getHeader("X-City");
            if (country != null && !country.isBlank()) {
                return (city != null && !city.isBlank()) ? city + ", " + country : country;
            }
        }
        if (ip == null || ip.isBlank() || "127.0.0.1".equals(ip) || "0:0:0:0:0:0:0:1".equals(ip) || "::1".equals(ip)) {
            return "Localhost (Same Machine)";
        }
        if (ip.startsWith("10.") || ip.startsWith("192.168.") || ip.startsWith("172.")) {
            return "Private LAN / Internal Network";
        }
        return "Public Internet (" + ip + ")";
    }

    private String extractClientIp(HttpServletRequest request) {
        if (request == null) return "localhost";
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private String nowIst() {
        return ZonedDateTime.now(scannerService.getAppZoneId()).format(TS_FMT);
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }
}
