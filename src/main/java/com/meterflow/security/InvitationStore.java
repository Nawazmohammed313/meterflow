package com.meterflow.security;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Role-assignment invitations (demo).
 *
 * <p>Flow: an {@code OWNER} creates an invitation ({@code POST /auth/admin/invitations}) naming a
 * username, tenant and roles. The invitation token (48h expiry, single-use) is returned in the
 * response. In production that token is emailed to the invitee; this demo has no mail sender, so
 * the token is returned to the inviter and the docs say so — the invitation itself, its expiry and
 * its single-use property are real. Accepting ({@code POST /auth/demo/accept-invitation}) with a
 * password creates the user in {@link DemoUserStore} with exactly the invited tenant and roles: the
 * invitee cannot escalate by asking for more. In-memory for the demo; production persists
 * invitations with the user table.
 */
@Component
public class InvitationStore {

  public record Invitation(
      String token,
      String username,
      String tenantId,
      List<String> roles,
      List<String> subjects,
      Instant expiresAt,
      boolean used) {}

  private static final Duration TTL = Duration.ofHours(48);

  private final Map<String, Invitation> invitations = new ConcurrentHashMap<>();
  private final Clock clock;

  public InvitationStore() {
    this(Clock.systemUTC());
  }

  public InvitationStore(Clock clock) {
    this.clock = clock;
  }

  public Invitation create(
      String username, String tenantId, List<String> roles, List<String> subjects) {
    List<String> knownRoles = roles.stream().filter(Roles::isKnown).toList();
    if (username == null
        || username.isBlank()
        || tenantId == null
        || tenantId.isBlank()
        || knownRoles.isEmpty()) {
      throw new IllegalArgumentException("invitation needs a username, tenant and a known role");
    }
    byte[] bytes = new byte[24];
    new SecureRandom().nextBytes(bytes);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    Invitation invitation =
        new Invitation(
            token,
            username,
            tenantId,
            knownRoles,
            List.copyOf(subjects),
            clock.instant().plus(TTL),
            false);
    invitations.put(token, invitation);
    return invitation;
  }

  /** Consumes a valid invitation (single-use). Empty when unknown, expired or already used. */
  public Optional<Invitation> consume(String token) {
    Invitation invitation = invitations.get(token);
    if (invitation == null
        || invitation.used()
        || clock.instant().isAfter(invitation.expiresAt())) {
      return Optional.empty();
    }
    Invitation used =
        new Invitation(
            invitation.token(),
            invitation.username(),
            invitation.tenantId(),
            invitation.roles(),
            invitation.subjects(),
            invitation.expiresAt(),
            true);
    invitations.put(token, used);
    return Optional.of(used);
  }
}
