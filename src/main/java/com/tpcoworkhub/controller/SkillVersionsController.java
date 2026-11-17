package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.security.ScanReport;
import com.tpcoworkhub.service.SkillsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import java.util.function.Supplier;

@RestController
@RequestMapping("/tpcoworkapi/skill-versions")
public class SkillVersionsController {

    @Autowired
    private SkillsService skillsService;

    @GetMapping("/files")
    public Result<SkillsService.FileContent> file(
            @RequestParam String versionId,
            @RequestParam String path,
            HttpServletRequest request) {
        try {
            return Result.success(skillsService.fileContent(currentUser(request), versionId, path));
        } catch (SecurityException e) {
            return Result.error(403, e.getMessage());
        } catch (IllegalArgumentException e) {
            return Result.error(404, e.getMessage());
        }
    }

    /** 对比同一技能的两个版本（文件级）。 */
    @GetMapping("/diff")
    public Result<SkillsService.VersionDiff> diff(@RequestParam String from, @RequestParam String to, HttpServletRequest request) {
        return handle(() -> skillsService.diffVersions(currentUser(request), from, to));
    }

    /** 撤回版本（仅作者/管理员）。 */
    @DeleteMapping("/{versionId}")
    public Result<SkillsService.VersionChange> withdraw(@PathVariable String versionId, HttpServletRequest request) {
        return handle(() -> skillsService.withdrawVersion(currentUser(request), versionId));
    }

    /** 设为当前版本 / 回滚（仅作者/管理员）。 */
    @PostMapping("/{versionId}/current")
    public Result<SkillsService.VersionChange> setCurrent(@PathVariable String versionId, HttpServletRequest request) {
        return handle(() -> skillsService.setCurrentVersion(currentUser(request), versionId));
    }

    /** 读取安全扫描报告（未扫描时会先扫描）。 */
    @GetMapping("/{versionId}/scan")
    public Result<ScanReport> scan(@PathVariable String versionId, HttpServletRequest request) {
        return handle(() -> skillsService.scanReport(currentUser(request), versionId));
    }

    /** 重新扫描（仅作者/管理员）。 */
    @PostMapping("/{versionId}/scan")
    public Result<ScanReport> rescan(@PathVariable String versionId, HttpServletRequest request) {
        return handle(() -> skillsService.rescanVersion(currentUser(request), versionId));
    }

    private static <T> Result<T> handle(Supplier<T> action) {
        try {
            return Result.success(action.get());
        } catch (SecurityException e) {
            return Result.error(403, e.getMessage());
        } catch (IllegalArgumentException e) {
            return Result.error(400, e.getMessage());
        }
    }

    private static AuthUser currentUser(HttpServletRequest request) {
        return (AuthUser) request.getAttribute(AuthInterceptor.AUTH_USER_ATTR);
    }
}
