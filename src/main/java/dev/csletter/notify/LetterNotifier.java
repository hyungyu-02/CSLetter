package dev.csletter.notify;

/** 레터 생성 성공을 운영자에게 알립니다. 구현은 예외를 던지지 않아야 하며, 실패해도 생성 결과에 영향을 주지 않습니다. */
public interface LetterNotifier {
    void letterGenerated(GeneratedLetter letter);

    LetterNotifier DISABLED = letter -> { };
}
