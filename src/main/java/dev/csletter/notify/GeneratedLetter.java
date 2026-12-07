package dev.csletter.notify;

import java.time.Instant;

/** 생성·검증을 통과해 공개된 레터. 운영자 알림에만 쓰고 구독자 정보는 담지 않습니다. */
public record GeneratedLetter(long sortOrder, String category, String title, String markdown,
                              int cycle, int attempt, Instant publishedAt) {}
