package org.example.platform.security;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Evaluates the role checks of {@code @PreAuthorize} expressions against a verified access token.
 * <p>
 * By the time this class is consulted, the resource server has already checked the token's signature against the
 * issuer's published keys, as well as issuer, audience and expiry. A token that failed any of these checks never
 * becomes an {@link Authentication}, so the roles read here can be trusted.
 * <p>
 * Two kinds of roles are distinguished and never mixed:
 * <ul>
 *   <li>user roles in the claim {@code userroles}, valid regardless of the business partner a request concerns;</li>
 *   <li>business-partner roles in the claim {@code bproles}, a map from the partner's identification number to the
 *       roles the person holds for that partner only.</li>
 * </ul>
 * Role names are composed of a resource and an operation, joined by an underscore, for example
 * {@code permit_approve}.
 */
public class RoleVerifier {

    static final String USER_ROLES_CLAIM = "userroles";
    static final String PARTNER_ROLES_CLAIM = "bproles";

    /**
     * Whether the caller holds the user role for the given resource and operation.
     *
     * @param authentication the current authentication
     * @param resource       the resource part of the role name, e.g. {@code permit}
     * @param operation      the operation part of the role name, e.g. {@code read}
     */
    public boolean hasRole(Authentication authentication, String resource, String operation) {
        Jwt token = verifiedToken(authentication);
        if (token == null) {
            return false;
        }
        return userRoles(token).contains(roleName(resource, operation));
    }

    /**
     * Whether the caller holds the role for the given resource and operation for exactly this business partner.
     * Holding the role for another partner, or as a user role, does not satisfy this check.
     *
     * @param authentication the current authentication
     * @param resource       the resource part of the role name
     * @param operation      the operation part of the role name
     * @param partnerId      the identification number of the partner the request concerns
     */
    public boolean hasBusinessPartnerRole(Authentication authentication, String resource, String operation,
                                          String partnerId) {
        Objects.requireNonNull(partnerId, "A business-partner role check needs the partner the request concerns");
        Jwt token = verifiedToken(authentication);
        if (token == null) {
            return false;
        }
        return partnerRoles(token).getOrDefault(partnerId, List.of()).contains(roleName(resource, operation));
    }

    /**
     * Builds the semantic role name from its parts. Both parts must be lower-case words; anything else is a
     * programming error in the expression and fails loudly instead of silently never matching.
     */
    static String roleName(String resource, String operation) {
        if (!resource.matches("[a-z][a-z0-9-]*") || !operation.matches("[a-z][a-z0-9-]*")) {
            throw new IllegalArgumentException("Invalid role parts: '" + resource + "', '" + operation + "'");
        }
        return resource + "_" + operation;
    }

    private static Jwt verifiedToken(Authentication authentication) {
        if (authentication instanceof JwtAuthenticationToken jwtAuthentication && authentication.isAuthenticated()) {
            return jwtAuthentication.getToken();
        }
        return null;
    }

    private static Collection<String> userRoles(Jwt token) {
        List<String> roles = token.getClaimAsStringList(USER_ROLES_CLAIM);
        return roles == null ? List.of() : roles;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<String>> partnerRoles(Jwt token) {
        Object claim = token.getClaims().get(PARTNER_ROLES_CLAIM);
        if (claim instanceof Map<?, ?> map) {
            return (Map<String, List<String>>) map;
        }
        return Map.of();
    }
}
