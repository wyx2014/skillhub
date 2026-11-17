package com.tpcoworkhub.security;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class SecurityFinding {
    private String ruleId;
    /** critical / high / medium / low */
    private String severity;
    /** secret / destructive / execution / persistence / sensitive-data / network / prompt-injection / obfuscation */
    private String category;
    private String title;
    private String path;
    private Integer line;
    /** The offending line, trimmed to a window around the match. Secrets are masked. */
    private String snippet;
}
