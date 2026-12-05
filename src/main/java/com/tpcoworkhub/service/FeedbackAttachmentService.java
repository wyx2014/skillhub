package com.tpcoworkhub.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.tpcoworkhub.entity.Feedback;
import com.tpcoworkhub.entity.FeedbackAttachment;
import com.tpcoworkhub.mapper.FeedbackAttachmentMapper;
import com.tpcoworkhub.mapper.FeedbackMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;

/** Atomically replaces feedback attachments in DB and deletes replaced disk files only after commit. */
@Service
public class FeedbackAttachmentService {
    private final FeedbackMapper feedbackMapper;
    private final FeedbackAttachmentMapper attachmentMapper;
    private final FeedbackStorageService storageService;

    @Autowired
    public FeedbackAttachmentService(FeedbackMapper feedbackMapper,
                                     @Autowired(required = false) FeedbackAttachmentMapper attachmentMapper,
                                     @Autowired(required = false) FeedbackStorageService storageService) {
        this.feedbackMapper = feedbackMapper;
        this.attachmentMapper = attachmentMapper;
        this.storageService = storageService;
    }

    @Transactional(rollbackFor = Exception.class)
    public int replaceAttachments(String feedbackId, FeedbackAttachment newLogAttachment, boolean replaceImages,
                                  List<FeedbackAttachment> newImageAttachments, LambdaUpdateWrapper<Feedback> feedbackUpdate) {
        List<String> stalePaths = new ArrayList<>();
        if (attachmentMapper != null && newLogAttachment != null) {
            deleteExistingKind(feedbackId, FeedbackStorageService.KIND_LOG_ARCHIVE, stalePaths);
            attachmentMapper.insert(newLogAttachment);
        }
        if (attachmentMapper != null && replaceImages) {
            deleteExistingKind(feedbackId, FeedbackStorageService.KIND_IMAGE, stalePaths);
            if (newImageAttachments != null) {
                for (FeedbackAttachment img : newImageAttachments) attachmentMapper.insert(img);
            }
        }
        int updated = feedbackUpdate != null ? feedbackMapper.update(null, feedbackUpdate) : 0;
        if (storageService != null && !stalePaths.isEmpty()) {
            final List<String> snapshot = new ArrayList<>(stalePaths);
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCommit() {
                        for (String p : snapshot) storageService.deleteQuietly(p);
                    }
                });
            } else {
                for (String p : snapshot) storageService.deleteQuietly(p);
            }
        }
        return updated;
    }

    private void deleteExistingKind(String feedbackId, String kind, List<String> stalePaths) {
        List<FeedbackAttachment> oldRows = attachmentMapper.selectList(Wrappers.<FeedbackAttachment>lambdaQuery()
                .eq(FeedbackAttachment::getFeedbackId, feedbackId).eq(FeedbackAttachment::getKind, kind));
        if (oldRows != null) {
            for (FeedbackAttachment old : oldRows) {
                if (old.getStoragePath() != null) stalePaths.add(old.getStoragePath());
            }
        }
        attachmentMapper.delete(Wrappers.<FeedbackAttachment>lambdaQuery()
                .eq(FeedbackAttachment::getFeedbackId, feedbackId).eq(FeedbackAttachment::getKind, kind));
    }
}
