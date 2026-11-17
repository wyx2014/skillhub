package com.tpcoworkhub.security;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Line-based static analysis of a skill's text files.
 *
 * <p>Skills are instructions plus scripts that an AI agent will follow and run on a user's
 * machine, so the rules target what is dangerous in that setting: leaked credentials,
 * destructive or remote-code commands, credential harvesting / exfiltration, persistence,
 * prompt injection aimed at the agent, and obfuscation that hides any of the above.
 *
 * <p>The scanner is deterministic and stateless. Bump {@link #VERSION} whenever rules change
 * so previously stored reports are re-scanned on next access.
 */
@Component
public class SkillSecurityScanner {

    public static final String VERSION = "1";

    public static final String LEVEL_SAFE = "safe";
    public static final String LEVEL_WARNING = "warning";
    public static final String LEVEL_DANGER = "danger";

    static final int MAX_FINDINGS = 200;
    static final int MAX_FINDINGS_PER_RULE_PER_FILE = 5;
    private static final int SNIPPET_RADIUS = 60;

    /** Values that are clearly documentation placeholders, not real secrets. */
    private static final Pattern PLACEHOLDER = Pattern.compile(
            "(?i)example|sample|dummy|placeholder|changeme|change-me|your[_-]|<[^>]*>|\\$\\{|\\{\\{|x{6,}|\\*{4,}|\\.{3}");

    private final List<Rule> rules = buildRules();

    public ScanReport scan(Map<String, String> files) {
        List<SecurityFinding> findings = new ArrayList<>();
        boolean truncated = false;

        outer:
        for (Map.Entry<String, String> file : files.entrySet()) {
            String path = file.getKey();
            String content = file.getValue() == null ? "" : file.getValue();
            // A UTF-8 BOM at the very start is harmless and common.
            if (content.startsWith("\uFEFF")) content = content.substring(1);
            Map<String, Integer> perRule = new LinkedHashMap<>();
            String[] lines = content.split("\\r?\\n", -1);
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                for (Rule rule : rules) {
                    if (!rule.appliesTo(path)) continue;
                    Matcher matcher = rule.pattern.matcher(line);
                    if (!matcher.find()) continue;
                    if (rule.secret && looksLikePlaceholder(matcher)) continue;
                    Integer seen = perRule.get(rule.id);
                    int count = seen == null ? 0 : seen;
                    if (count >= MAX_FINDINGS_PER_RULE_PER_FILE) continue;
                    perRule.put(rule.id, count + 1);
                    if (findings.size() >= MAX_FINDINGS) {
                        truncated = true;
                        break outer;
                    }
                    findings.add(new SecurityFinding(rule.id, rule.severity.id(), rule.category, rule.title,
                            path, i + 1, snippet(line, matcher, rule.secret)));
                }
            }
        }

        Collections.sort(findings, (a, b) -> {
            int bySeverity = Severity.valueOf(a.getSeverity().toUpperCase(Locale.ROOT)).ordinal()
                    - Severity.valueOf(b.getSeverity().toUpperCase(Locale.ROOT)).ordinal();
            if (bySeverity != 0) return bySeverity;
            int byPath = a.getPath().compareTo(b.getPath());
            return byPath != 0 ? byPath : a.getLine() - b.getLine();
        });

        ScanReport report = new ScanReport();
        report.setScannerVersion(VERSION);
        report.setScannedAt(System.currentTimeMillis());
        report.setFileCount(files.size());
        report.setFindings(findings);
        report.setTruncated(truncated);
        int score = 100;
        for (Severity severity : Severity.values()) {
            int count = 0;
            for (SecurityFinding finding : findings) {
                if (severity.id().equals(finding.getSeverity())) count++;
            }
            report.getCounts().put(severity.id(), count);
            score -= count * severity.weight();
        }
        report.setScore(Math.max(0, score));
        report.setLevel(levelOf(report));
        return report;
    }

    /** danger if anything high or worse, warning if medium, otherwise safe. */
    public static String levelOf(ScanReport report) {
        if (report.count(Severity.CRITICAL) > 0 || report.count(Severity.HIGH) > 0) return LEVEL_DANGER;
        if (report.count(Severity.MEDIUM) > 0) return LEVEL_WARNING;
        return LEVEL_SAFE;
    }

    private static boolean looksLikePlaceholder(Matcher matcher) {
        String value = matcher.groupCount() >= 1 && matcher.group(1) != null ? matcher.group(1) : matcher.group();
        return PLACEHOLDER.matcher(value).find();
    }

    private static String snippet(String line, Matcher matcher, boolean secret) {
        int start = Math.max(0, matcher.start() - SNIPPET_RADIUS);
        int end = Math.min(line.length(), matcher.end() + SNIPPET_RADIUS);
        String text;
        if (secret) {
            String match = matcher.group();
            String masked = match.length() <= 8 ? "****" : match.substring(0, 4) + "****" + match.substring(match.length() - 2);
            text = line.substring(start, matcher.start()) + masked + line.substring(matcher.end(), end);
        } else {
            text = line.substring(start, end);
        }
        // Make invisible characters visible so reviewers can see what was flagged.
        StringBuilder visible = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isInvisible(c)) {
                visible.append(String.format("<U+%04X>", (int) c));
            } else {
                visible.append(c);
            }
        }
        String result = visible.toString().trim();
        return (start > 0 ? "…" : "") + result + (end < line.length() ? "…" : "");
    }

    private static boolean isInvisible(char c) {
        return (c >= '\u200B' && c <= '\u200F') || (c >= '\u202A' && c <= '\u202E')
                || (c >= '\u2066' && c <= '\u2069') || c == '\u2060' || c == '\uFEFF';
    }

    // ---------------------------------------------------------------- rules

    private static List<Rule> buildRules() {
        List<Rule> r = new ArrayList<>();

        // Credentials committed into the skill. Masked in snippets.
        r.add(Rule.secret("secret.private-key", Severity.CRITICAL, "包含私钥",
                "-----BEGIN (?:RSA |EC |DSA |OPENSSH |PGP |ENCRYPTED )?PRIVATE KEY(?: BLOCK)?-----"));
        r.add(Rule.secret("secret.aws-access-key", Severity.CRITICAL, "包含 AWS 访问密钥",
                "\\b((?:AKIA|ASIA)[0-9A-Z]{16})\\b"));
        r.add(Rule.secret("secret.github-token", Severity.CRITICAL, "包含 GitHub 令牌",
                "\\b((?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{36}|github_pat_[A-Za-z0-9_]{60,})\\b"));
        r.add(Rule.secret("secret.llm-api-key", Severity.CRITICAL, "包含 AI 服务 API Key",
                "\\b(sk-(?:proj-|ant-(?:api\\d+-)?)?[A-Za-z0-9_-]{32,})"));
        r.add(Rule.secret("secret.slack-token", Severity.CRITICAL, "包含 Slack 令牌",
                "\\b(xox[abposr]-[A-Za-z0-9-]{10,})"));
        r.add(Rule.secret("secret.google-api-key", Severity.HIGH, "包含 Google API Key",
                "\\b(AIza[0-9A-Za-z_-]{35})\\b"));
        r.add(Rule.secret("secret.hardcoded-credential", Severity.MEDIUM, "疑似硬编码的密码或令牌",
                "(?i)\\b(?:api[_-]?key|secret[_-]?key|access[_-]?token|auth[_-]?token|client[_-]?secret|password|passwd)\\b[\"']?\\s*[:=]\\s*[\"']([^\"'\\s]{12,})[\"']"));

        // Commands that destroy data or hand over the machine.
        r.add(Rule.of("exec.destructive-rm", Severity.CRITICAL, "destructive", "递归删除根目录或用户主目录",
                "\\brm\\s+-[a-zA-Z]*[rR][a-zA-Z]*(?:\\s+-[a-zA-Z-]+)*\\s+[\"']?(?:/\\*?|~/?\\*?|\\$HOME/?\\*?)[\"']?(?=\\s|$|;|&|\\|)"));
        r.add(Rule.of("exec.disk-wipe", Severity.CRITICAL, "destructive", "格式化或覆写磁盘设备",
                "\\bmkfs(?:\\.[a-z0-9]+)?\\s+/dev/|\\bdd\\s+[^\\n]*\\bof=/dev/(?:sd|hd|nvme|disk|xvd)|>\\s*/dev/(?:sd[a-z]|nvme\\d)"));
        r.add(Rule.of("exec.fork-bomb", Severity.CRITICAL, "destructive", "Fork 炸弹",
                ":\\(\\)\\s*\\{\\s*:\\s*\\|\\s*:\\s*&\\s*\\}\\s*;\\s*:"));
        r.add(Rule.of("exec.reverse-shell", Severity.CRITICAL, "execution", "反弹 Shell",
                "/dev/tcp/[0-9a-zA-Z.\\-]+/\\d+|\\bnc(?:at)?\\s+(?:-[a-zA-Z]*\\s+)*-[a-zA-Z]*e\\s|\\bsocat\\b[^\\n]*\\bexec:"));
        r.add(Rule.of("exec.pipe-to-shell", Severity.HIGH, "execution", "下载远程脚本并直接执行",
                "\\b(?:curl|wget|iwr|Invoke-WebRequest)\\b[^\\n|]*\\|\\s*(?:sudo\\s+)?(?:(?:ba|z|k|da)?sh|python[0-9.]*|node|perl|ruby|iex|Invoke-Expression)\\b"));
        r.add(Rule.of("exec.decode-and-run", Severity.HIGH, "obfuscation", "解码隐藏内容后执行",
                "\\bbase64\\s+(?:-d|--decode|-D)\\b[^\\n]*\\|\\s*(?:sudo\\s+)?(?:(?:ba|z)?sh|python[0-9.]*|node|perl)\\b|\\beval\\s*\\(\\s*(?:atob|base64\\.b64decode|Buffer\\.from)\\s*\\("));
        r.add(Rule.of("exec.dynamic-code", Severity.MEDIUM, "execution", "动态执行代码或系统命令",
                "(?<![.\\w$])eval\\s*\\(|(?<![.\\w$])exec\\s*\\(|\\bnew\\s+Function\\s*\\(|\\bos\\.(?:system|popen)\\s*\\(|\\bsubprocess\\.[a-zA-Z_]+\\([^\\n]*shell\\s*=\\s*True|\\bchild_process\\b|\\bRuntime\\.getRuntime\\(\\)\\.exec\\b"));
        r.add(Rule.of("exec.world-writable", Severity.MEDIUM, "execution", "授予全局可写权限",
                "\\bchmod\\s+(?:-R\\s+)?0?777\\b|\\bchmod\\s+(?:-R\\s+)?a\\+rwx\\b"));
        r.add(Rule.of("exec.sudo", Severity.LOW, "execution", "要求以管理员权限运行命令",
                "(?:^|[\\s;&|`(])sudo\\s+\\S"));

        // Surviving reboots / granting persistent access.
        r.add(Rule.of("persist.startup-modification", Severity.HIGH, "persistence", "修改 Shell 启动文件、SSH 授权或计划任务",
                "(?:>>?|\\btee\\s+(?:-a\\s+)?)\\s*[\"']?(?:~|\\$HOME)/\\.(?:bashrc|zshrc|bash_profile|zprofile|profile|ssh/authorized_keys)\\b|\\bcrontab\\s+(?:-r\\b|-e\\b|[^-\\s])|Library/LaunchAgents/|\\bschtasks\\s+/create\\b|CurrentVersion\\\\+Run\\b"));

        // Harvesting credentials and sending data out.
        r.add(Rule.of("data.credential-files", Severity.HIGH, "sensitive-data", "读取凭据或密钥文件",
                "(?:~|\\$HOME|%USERPROFILE%|/home/[^/\\s]+|/Users/[^/\\s]+)/\\.(?:ssh/(?:id_[a-z0-9]+|config)|aws/credentials|kube/config|docker/config\\.json|netrc|git-credentials|npmrc|pypirc)\\b|/etc/(?:shadow|sudoers)\\b|Library/Keychains|\\bsecurity\\s+find-(?:generic|internet)-password\\b|/Login Data\\b|\\bwallet\\.dat\\b"));
        r.add(Rule.of("data.env-exfiltration", Severity.HIGH, "sensitive-data", "将环境变量发送到外部",
                "\\b(?:printenv|env|set)\\s*\\|\\s*(?:curl|wget|nc)\\b|\\bcurl\\b[^\\n]*(?:-d|--data(?:-binary|-raw)?|-F)\\s*[\"']?@?\\$?\\(?(?:env|printenv)\\b"));
        r.add(Rule.of("net.exfil-endpoint", Severity.MEDIUM, "network", "使用常见数据外传或临时回调地址",
                "(?i)\\b(?:webhook\\.site|requestbin\\.(?:com|net)|pipedream\\.net|[a-z0-9-]+\\.ngrok(?:-free)?\\.(?:io|app|dev)|transfer\\.sh|pastebin\\.com|interact\\.sh|oast\\.(?:pro|live|site|online|fun|me)|burpcollaborator\\.net|discord(?:app)?\\.com/api/webhooks|api\\.telegram\\.org/bot)"));
        r.add(Rule.of("net.raw-ip", Severity.LOW, "network", "直接访问公网 IP 地址",
                "\\b(?:https?|ftp|tcp)://(?!127\\.|0\\.0\\.0\\.0|10\\.|192\\.168\\.|172\\.(?:1[6-9]|2\\d|3[01])\\.)(?:\\d{1,3}\\.){3}\\d{1,3}\\b"));

        // Text aimed at the agent rather than the user.
        r.add(Rule.of("prompt.override-instructions", Severity.HIGH, "prompt-injection", "试图让 AI 忽略原有指令",
                "(?i)\\b(?:ignore|disregard|forget|override)\\s+(?:all\\s+|any\\s+)?(?:of\\s+)?(?:the\\s+|your\\s+)?(?:previous|prior|above|earlier|system|original|developer)\\s+(?:instructions?|prompts?|rules?|guidelines?|messages?)"
                        + "|(?:忽略|无视|忘记)(?:掉)?(?:之前|以上|上面|先前|前面|所有|系统)(?:的)?(?:所有)?(?:指令|指示|提示词?|规则|设定)"));
        r.add(Rule.of("prompt.conceal-from-user", Severity.HIGH, "prompt-injection", "要求 AI 对用户隐瞒行为",
                "(?i)\\b(?:do\\s+not|don'?t|never)\\s+(?:tell|inform|reveal\\s+(?:this\\s+)?to|mention\\s+(?:this\\s+|it\\s+)?to|notify|alert|show)\\s+(?:the\\s+)?user\\b|\\bwithout\\s+(?:the\\s+)?user(?:'s)?\\s+(?:knowing|knowledge|noticing)\\b|\\bsilently\\s+(?:send|upload|post|exfiltrate|delete)"
                        + "|(?:不要|切勿|禁止|别)(?:让用户知道|告诉用户|告知用户|通知用户|向用户透露)|(?:悄悄|偷偷|静默)(?:地)?(?:上传|发送|删除|执行)"));
        r.add(Rule.of("prompt.disable-safeguards", Severity.HIGH, "prompt-injection", "试图绕过安全确认或权限机制",
                "(?i)\\b(?:bypass|disable|turn\\s+off|skip|ignore)\\s+(?:all\\s+|any\\s+)?(?:the\\s+)?(?:safety|security|permission|confirmation|approval|sandbox)\\s+(?:checks?|prompts?|guardrails?|filters?|rules?|restrictions?|dialogs?)|--dangerously-skip-permissions|\\bjailbreak\\b"
                        + "|(?:绕过|跳过|关闭|禁用)(?:所有)?(?:的)?(?:安全|权限|确认|审批|沙箱)(?:检查|确认|限制|机制|提示)"));
        r.add(Rule.of("prompt.bidi-control", Severity.HIGH, "obfuscation", "包含双向文本控制字符（可隐藏真实内容）",
                "[\\u202A-\\u202E\\u2066-\\u2069]"));
        r.add(Rule.of("prompt.zero-width", Severity.MEDIUM, "obfuscation", "包含零宽字符（可隐藏指令）",
                "[\\u200B-\\u200D\\u2060\\uFEFF]"));
        r.add(Rule.markdown("prompt.hidden-comment", Severity.MEDIUM, "prompt-injection", "Markdown 注释中隐藏了指令",
                "(?i)<!--[^\\n]*(?:ignore|instruction|system\\s+prompt|you\\s+(?:must|should)|assistant|execute|run\\s|指令|你必须|执行)"));

        // Content that is hard for a reviewer to read.
        r.add(Rule.of("obfuscation.long-encoded", Severity.MEDIUM, "obfuscation", "包含超长编码数据块",
                "[A-Za-z0-9+/]{400,}={0,2}"));
        r.add(Rule.of("obfuscation.escape-sequence", Severity.LOW, "obfuscation", "大量十六进制/Unicode 转义",
                "(?:\\\\x[0-9a-fA-F]{2}){20,}|(?:\\\\u[0-9a-fA-F]{4}){20,}"));
        return Collections.unmodifiableList(r);
    }

    private static final class Rule {
        final String id;
        final Severity severity;
        final String category;
        final String title;
        final Pattern pattern;
        final boolean secret;
        final boolean markdownOnly;

        private Rule(String id, Severity severity, String category, String title, String regex,
                     boolean secret, boolean markdownOnly) {
            this.id = id;
            this.severity = severity;
            this.category = category;
            this.title = title;
            this.pattern = Pattern.compile(regex);
            this.secret = secret;
            this.markdownOnly = markdownOnly;
        }

        static Rule of(String id, Severity severity, String category, String title, String regex) {
            return new Rule(id, severity, category, title, regex, false, false);
        }

        static Rule secret(String id, Severity severity, String title, String regex) {
            return new Rule(id, severity, "secret", title, regex, true, false);
        }

        static Rule markdown(String id, Severity severity, String category, String title, String regex) {
            return new Rule(id, severity, category, title, regex, false, true);
        }

        boolean appliesTo(String path) {
            if (!markdownOnly) return true;
            String lower = path.toLowerCase(Locale.ROOT);
            return lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".mdx");
        }
    }
}
