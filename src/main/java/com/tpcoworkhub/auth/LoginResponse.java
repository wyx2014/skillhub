package com.tpcoworkhub.auth;

import com.tpcoworkhub.entity.Users;
import lombok.Data;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Login response shared with the internal authentication API. Times are Unix seconds. */
@Data
public class LoginResponse {
    private String sub;
    private String clientId;
    private String iss;
    private String tokenType = "Bearer";
    private String accessToken;
    private String refreshToken;
    private List<String> aud;
    private String license;
    private long nbf;
    private UserInfo userInfo;
    private List<String> scope = Collections.singletonList("server");
    private long exp;
    private long expiresIn;
    private long iat;
    private String jti;

    /** Explicitly selected public fields; never serialize the persisted password hash. */
    @Data
    public static class UserInfo {
        private final String password = null;
        private String username;
        private List<String> authorities = Collections.emptyList();
        private final Boolean accountNonExpired = null;
        private final Boolean accountNonLocked = null;
        private final Boolean credentialsNonExpired = null;
        private boolean enabled = true;
        private String id;
        private final String deptId = null;
        private final String phone = null;
        private String name;
        private Map<String, Object> attributes = Collections.emptyMap();
        private String role;

        public UserInfo(Users user) {
            id = user.getId();
            username = user.getUsername();
            name = user.getUsername();
            role = user.getRole();
        }
    }
}
