package com.agentforge.model;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.agentforge.agent.AgentRepository;
import com.agentforge.audit.AuditLogService;
import com.agentforge.common.error.ApiException;
import com.agentforge.model.dto.CreateModelConnectionRequest;
import com.agentforge.model.dto.ModelConnectionResponse;
import com.agentforge.model.dto.UpdateModelConnectionRequest;
import com.agentforge.security.CredentialCipher;
import com.agentforge.workspace.WorkspaceAccess;
import com.agentforge.workspace.WorkspaceRole;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Workspace model connection metadata and encrypted credential storage.
 * Read: any workspace member. Write: ADMIN or OWNER.
 */
@Service
public class ModelConnectionService {

    private final ModelConnectionRepository repository;
    private final WorkspaceAccess access;
    private final CredentialCipher cipher;
    private final AgentRepository agentRepository;
    private AuditLogService auditLogService;

    @Autowired(required = false)
    void setAuditLogService(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    private void audit(UUID workspaceId, UUID actorId, String action, UUID connectionId, String summary, Map<String, Object> meta) {
        if (auditLogService != null) {
            auditLogService.record(
                    workspaceId, actorId, action, "MODEL_CONNECTION",
                    connectionId == null ? null : connectionId.toString(),
                    "SUCCESS", summary, meta);
        }
    }

    public ModelConnectionService(
            ModelConnectionRepository repository,
            WorkspaceAccess access,
            CredentialCipher cipher,
            AgentRepository agentRepository) {
        this.repository = repository;
        this.access = access;
        this.cipher = cipher;
        this.agentRepository = agentRepository;
    }

    @Transactional
    public ModelConnectionResponse create(UUID actorId, CreateModelConnectionRequest request) {
        access.requireRole(request.workspaceId(), actorId, WorkspaceRole.ADMIN);

        String name = requireName(request.name());
        if (repository.existsByWorkspaceIdAndName(request.workspaceId(), name)) {
            throw ApiException.conflict(
                    "model_connection_exists", "A model connection with this name already exists");
        }

        ModelConnection connection = new ModelConnection();
        connection.setWorkspaceId(request.workspaceId());
        connection.setName(name);
        connection.setProvider(request.provider());
        connection.setBaseUrl(validateBaseUrl(request.provider(), request.baseUrl()));
        connection.setDefaultModel(trimToNull(request.defaultModel()));
        connection.setApiKeyCiphertext(encryptIfPresent(request.apiKey()));
        ModelConnection saved = repository.save(connection);
        audit(saved.getWorkspaceId(), actorId, "MODEL_CONNECTION_CREATED", saved.getId(),
                "Created model connection " + saved.getName(),
                Map.of("provider", saved.getProvider().value(), "hasApiKey", saved.getApiKeyCiphertext() != null));
        return ModelConnectionResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public List<ModelConnectionResponse> list(UUID workspaceId, UUID actorId) {
        access.requireMember(workspaceId, actorId);
        return repository.findByWorkspaceIdOrderByNameAsc(workspaceId).stream()
                .map(ModelConnectionResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public ModelConnectionResponse get(UUID connectionId, UUID actorId) {
        ModelConnection connection = requireConnection(connectionId);
        access.requireMember(connection.getWorkspaceId(), actorId);
        return ModelConnectionResponse.from(connection);
    }

    @Transactional
    public ModelConnectionResponse update(
            UUID connectionId, UUID actorId, UpdateModelConnectionRequest request) {
        ModelConnection connection = requireConnection(connectionId);
        access.requireRole(connection.getWorkspaceId(), actorId, WorkspaceRole.ADMIN);

        if (request.name() != null) {
            String name = requireName(request.name());
            if (!name.equals(connection.getName())) {
                if (repository.existsByWorkspaceIdAndNameAndIdNot(
                        connection.getWorkspaceId(), name, connection.getId())) {
                    throw ApiException.conflict(
                            "model_connection_exists", "A model connection with this name already exists");
                }
                connection.setName(name);
            }
        }
        if (request.baseUrl() != null) {
            connection.setBaseUrl(validateBaseUrl(connection.getProvider(), request.baseUrl()));
        }
        if (request.defaultModel() != null) {
            connection.setDefaultModel(trimToNull(request.defaultModel()));
        }
        if (request.apiKey() != null) {
            if (request.apiKey().isBlank()) {
                connection.setApiKeyCiphertext(null);
            } else {
                connection.setApiKeyCiphertext(cipher.encrypt(request.apiKey().trim()));
            }
        }
        ModelConnection saved = repository.save(connection);
        audit(saved.getWorkspaceId(), actorId, "MODEL_CONNECTION_UPDATED", saved.getId(),
                "Updated model connection " + saved.getName(),
                Map.of("provider", saved.getProvider().value(), "hasApiKey", saved.getApiKeyCiphertext() != null));
        return ModelConnectionResponse.from(saved);
    }

    @Transactional
    public void delete(UUID connectionId, UUID actorId) {
        ModelConnection connection = requireConnection(connectionId);
        access.requireRole(connection.getWorkspaceId(), actorId, WorkspaceRole.ADMIN);
        agentRepository.clearModelConnection(connectionId);
        repository.delete(connection);
        audit(connection.getWorkspaceId(), actorId, "MODEL_CONNECTION_DELETED", connection.getId(),
                "Deleted model connection " + connection.getName(),
                Map.of("provider", connection.getProvider().value()));
    }

    private ModelConnection requireConnection(UUID connectionId) {
        return repository.findById(connectionId)
                .orElseThrow(() -> ApiException.notFound("Model connection not found"));
    }

    private String encryptIfPresent(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            return null;
        }
        return cipher.encrypt(apiKey.trim());
    }

    private static String requireName(String rawName) {
        String name = rawName.trim();
        if (name.isEmpty()) {
            throw ApiException.badRequest("validation_error", "Model connection name must not be blank");
        }
        return name;
    }

    /**
     * Validates a provider base URL and blocks server-side request forgery (SSRF).
     * Ollama may use a local or private address because it runs on the host.
     * Cloud providers must use HTTPS and a public host name or address.
     * Host names are checked as text; DNS is not resolved at save time.
     */
    public static String validateBaseUrl(Provider provider, String rawBaseUrl) {
        String baseUrl = trimToNull(rawBaseUrl);
        if (baseUrl == null) {
            return null;
        }
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            throw ApiException.badRequest("invalid_base_url", "Base URL must start with http:// or https://");
        }
        URI uri;
        try {
            uri = new URI(baseUrl);
        } catch (URISyntaxException ex) {
            throw ApiException.badRequest("invalid_base_url", "Base URL is not a valid URL");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw ApiException.badRequest("invalid_base_url", "Base URL must include a host name");
        }
        if (uri.getRawUserInfo() != null) {
            throw ApiException.badRequest("invalid_base_url", "Base URL must not include user credentials");
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        // Always block cloud metadata & link-local endpoints — even for Ollama!
        if (isMetadataOrLinkLocal(normalized)) {
            throw ApiException.badRequest(
                    "invalid_base_url", "Base URL must not point to cloud metadata or link-local addresses");
        }
        if (provider == Provider.OLLAMA) {
            return baseUrl;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw ApiException.badRequest(
                    "invalid_base_url", "Cloud provider base URL must use https://");
        }
        if (isLocalHostname(normalized) || isPrivateAddress(normalized)) {
            throw ApiException.badRequest(
                    "invalid_base_url", "Base URL must not point to a local or private network address");
        }
        return baseUrl;
    }

    private static boolean isMetadataOrLinkLocal(String host) {
        if (host.equals("169.254.169.254")
                || host.startsWith("169.254.")
                || host.equals("100.100.100.200")
                || host.equals("metadata.google.internal")
                || host.equals("metadata.goog")
                || host.equals("metadata")
                || host.equals("2852039166")
                || host.equals("0xa9fea9fe")
                || host.equals("0xa9.0xfe.0xa9.0xfe")) {
            return true;
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            String inner = host.substring(1, host.length() - 1).toLowerCase(Locale.ROOT);
            return inner.startsWith("fe80:") || inner.equals("fd00:ec2::254");
        }
        return false;
    }

    private static boolean isLocalHostname(String host) {
        return host.equals("localhost")
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal");
    }

    private static boolean isPrivateAddress(String host) {
        if (host.startsWith("[") && host.endsWith("]")) {
            return isBlockedAddress(host.substring(1, host.length() - 1));
        }
        String[] parts = host.split("\\.");
        boolean numeric = true;
        for (String part : parts) {
            if (!part.matches("0x[0-9a-f]+|[0-9]+")) {
                numeric = false;
                break;
            }
        }
        // Block numeric shorthand forms such as 127.1, 2130706433 and 0x7f.0.0.1.
        if (numeric && (parts.length != 4 || host.contains("0x"))) {
            return true;
        }
        if (parts.length != 4) {
            return false;
        }
        int[] octets = new int[4];
        try {
            for (int i = 0; i < 4; i++) {
                if (parts[i].isEmpty() || parts[i].length() > 3) {
                    return false;
                }
                octets[i] = Integer.parseInt(parts[i]);
                if (octets[i] < 0 || octets[i] > 255) {
                    return false;
                }
            }
        } catch (NumberFormatException ex) {
            return false;
        }
        return octets[0] == 10
                || octets[0] == 127
                || octets[0] == 0
                || (octets[0] == 169 && octets[1] == 254)
                || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31)
                || (octets[0] == 192 && octets[1] == 168)
                || (octets[0] == 100 && octets[1] >= 64 && octets[1] <= 127);
    }

    private static boolean isBlockedAddress(String ipv6Literal) {
        InetAddress address;
        try {
            address = InetAddress.getByName(ipv6Literal);
        } catch (UnknownHostException ex) {
            return true;
        }
        return address.isLoopbackAddress()
                || address.isAnyLocalAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()
                || (address instanceof Inet6Address
                        && (address.getAddress()[0] & 0xfe) == 0xfc);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
