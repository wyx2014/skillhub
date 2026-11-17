package com.tpcoworkhub.auth;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class AuthUser {
    private String id;
    private String username;
    private String role;
}
