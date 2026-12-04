package com.tpcoworkhub.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.tpcoworkhub.entity.Feedback;
import com.tpcoworkhub.entity.FeedbackAttachment;
import com.tpcoworkhub.mapper.FeedbackAttachmentMapper;
import com.tpcoworkhub.mapper.FeedbackMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

class FeedbackAttachmentServiceTest {
    @TempDir Path storageDir;
    private FeedbackMapper feedbackMapper;
    private FeedbackAttachmentMapper attachmentMapper;
    private FeedbackStorageService storageService;
    private FeedbackAttachmentService service;
    private TransactionTemplate txTemplate;

    @BeforeEach
    void setUp() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, "fb-tx"), Feedback.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, "att-tx"), FeedbackAttachment.class);
        feedbackMapper = mock(FeedbackMapper.class);
        attachmentMapper = mock(FeedbackAttachmentMapper.class);
        storageService = new FeedbackStorageService(storageDir);
        service = new FeedbackAttachmentService(feedbackMapper, attachmentMapper, storageService);
        txTemplate = new TransactionTemplate(new AbstractPlatformTransactionManager() {
            @Override protected Object doGetTransaction() { return new Object(); }
            @Override protected void doBegin(Object tx, TransactionDefinition def) {}
            @Override protected void doCommit(DefaultTransactionStatus st) {}
            @Override protected void doRollback(DefaultTransactionStatus st) {}
        });
    }

    @Test
    void deletesOldFileOnlyAfterCommitAndPreservesOldFileOnRollback() throws Exception {
        assertNotNull(FeedbackAttachmentService.class.getMethod("replaceAttachments",
                String.class, FeedbackAttachment.class, boolean.class, List.class, LambdaUpdateWrapper.class)
                .getAnnotation(Transactional.class));

        byte[] zip = sampleZip();
        FeedbackStorageService.StoredFile old1 = storageService.storeLogArchiveBytes("issue-1", "old-1", zip);
        FeedbackStorageService.StoredFile new1 = storageService.storeLogArchiveBytes("issue-1", "new-1", zip);
        when(attachmentMapper.selectList(any())).thenReturn(Collections.singletonList(att("old-1", "issue-1", old1.getStoragePath())));
        when(feedbackMapper.update(isNull(), any())).thenReturn(1);

        txTemplate.execute(st -> {
            service.replaceAttachments("issue-1", att("new-1", "issue-1", new1.getStoragePath()), false,
                    Collections.<FeedbackAttachment>emptyList(), Wrappers.<Feedback>lambdaUpdate().eq(Feedback::getId, "issue-1").set(Feedback::getLogStatus, "uploaded"));
            assertTrue(Files.isRegularFile(old1.getAbsolutePath()), "Old file must remain until commit");
            return null;
        });
        assertFalse(Files.exists(old1.getAbsolutePath()), "Old file must be deleted after commit");
        assertTrue(Files.isRegularFile(new1.getAbsolutePath()));

        FeedbackStorageService.StoredFile old2 = storageService.storeLogArchiveBytes("issue-2", "old-2", zip);
        FeedbackStorageService.StoredFile new2 = storageService.storeLogArchiveBytes("issue-2", "new-2", zip);
        when(attachmentMapper.selectList(any())).thenReturn(Collections.singletonList(att("old-2", "issue-2", old2.getStoragePath())));
        doThrow(new RuntimeException("db rollback")).when(feedbackMapper).update(isNull(), any());

        assertThrows(RuntimeException.class, () -> txTemplate.execute(st -> {
            service.replaceAttachments("issue-2", att("new-2", "issue-2", new2.getStoragePath()), false,
                    Collections.<FeedbackAttachment>emptyList(), Wrappers.<Feedback>lambdaUpdate().eq(Feedback::getId, "issue-2").set(Feedback::getLogStatus, "uploaded"));
            return null;
        }));
        assertTrue(Files.isRegularFile(old2.getAbsolutePath()), "Old file must be preserved on rollback");
    }

    private static FeedbackAttachment att(String id, String fbId, String path) {
        FeedbackAttachment a = new FeedbackAttachment();
        a.setId(id); a.setFeedbackId(fbId); a.setKind(FeedbackStorageService.KIND_LOG_ARCHIVE); a.setStoragePath(path);
        return a;
    }

    private static byte[] sampleZip() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            zos.putNextEntry(new ZipEntry("manifest.json")); zos.write("{\"schemaVersion\":2}".getBytes(StandardCharsets.UTF_8)); zos.closeEntry();
        }
        return out.toByteArray();
    }
}
