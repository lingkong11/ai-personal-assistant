package com.ai.kb.dto;

import lombok.Data;

/** 创建笔记请求 DTO。 */
@Data
public class CreateNoteRequest {
    private String content;
    private String tags;
}
