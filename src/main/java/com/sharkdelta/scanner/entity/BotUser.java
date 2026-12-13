
package com.sharkdelta.scanner.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@Entity
@Table(name = "bot_users")
public class BotUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Full name
    @NotBlank(message = "Name is required")
    @Size(min = 2, max = 100, message = "Name must be between 2 and 100 characters")
    @Pattern(
        regexp = "^[\\p{L}][\\p{L} .'-]*$",
        message = "Name contains invalid characters"
    )
    @Column(nullable = false, length = 100)
    private String name;

    // Username
    @NotBlank(message = "Username is required")
    @Size(min = 3, max = 64, message = "Username must be between 3 and 64 characters")
    @Pattern(
        regexp = "^[a-zA-Z0-9_]+$",
        message = "Username can contain letters, numbers and underscore only"
    )
    @Column(nullable = false, unique = true, length = 64)
    private String username;

    // Email
    @NotBlank(message = "Email is required")
    @Email(message = "Please enter a valid email address")
    @Size(max = 120, message = "Email cannot exceed 120 characters")
    @Column(nullable = false, unique = true, length = 120)
    private String email;

    // Indian mobile number
    @NotBlank(message = "Mobile number is required")
    @Pattern(
        regexp = "^[6-9][0-9]{9}$",
        message = "Enter a valid 10-digit Indian mobile number"
    )
    @Column(nullable = false, unique = true, length = 10)
    private String mobileNumber;

    // Password hash
    @NotBlank(message = "Password hash is required")
    @Size(max = 120)
    @Column(nullable = false, length = 120)
    private String passwordHash;

    // User role
    @NotBlank(message = "Role is required")
    @Pattern(
        regexp = "OPERATOR|ADMIN",
        message = "Role must be OPERATOR or ADMIN"
    )
    @Column(nullable = false, length = 32)
    private String role = "OPERATOR";

    @Column(nullable = false)
    private int failedAttempts = 0;

    @Column(nullable = false)
    private long lockedUntilEpochMs = 0L;

    @NotBlank(message = "Creation timestamp is required")
    @Column(nullable = false, length = 48)
    private String createdAtIst;

    public BotUser() {}

    public BotUser(
            String name,
            String username,
            String email,
            String mobileNumber,
            String passwordHash,
            String role,
            String createdAtIst) {

        this.name = name;
        this.username = username;
        this.email = email;
        this.mobileNumber = mobileNumber;
        this.passwordHash = passwordHash;
        this.role = role;
        this.createdAtIst = createdAtIst;
    }

    public Long getId() { return id; }
    public String getName() { return name; }
    public String getUsername() { return username; }
    public String getEmail() { return email; }
    public String getMobileNumber() { return mobileNumber; }
    public String getPasswordHash() { return passwordHash; }
    public String getRole() { return role; }
    public int getFailedAttempts() { return failedAttempts; }
    public long getLockedUntilEpochMs() { return lockedUntilEpochMs; }
    public String getCreatedAtIst() { return createdAtIst; }

    public void setFailedAttempts(int failedAttempts) {
        this.failedAttempts = failedAttempts;
    }

    public void setLockedUntilEpochMs(long lockedUntilEpochMs) {
        this.lockedUntilEpochMs = lockedUntilEpochMs;
    }
}
