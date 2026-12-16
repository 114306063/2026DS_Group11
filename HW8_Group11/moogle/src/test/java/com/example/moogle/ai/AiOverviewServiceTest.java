package com.example.moogle.ai;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.example.moogle.ai.AiOverviewModels.*;
import static org.junit.jupiter.api.Assertions.*;

class AiOverviewServiceTest {
    private static final AiOverviewSettings ON = new AiOverviewSettings(true, "qwen2.5:3b", Duration.ofSeconds(3));
    private static final List<SearchInput> INPUT = List.of(
            new SearchInput("Song", "https://example.com/song", "A music recording."),
            new SearchInput("Album", "https://example.org/album", "A related album."));
    private static Map<String, Object> answer(Object... ids) {
        return Map.of("sections", List.of(Map.of("heading", "Music", "items", List.of(
                Map.of("text", "這是一份音樂錄音資料。", "sourceIds", List.of(ids))))));
    }
    @Test void validOutputUsesOnlyOriginalCitations() {
        var result = new AiOverviewService(ON, (q,s) -> answer(2,2)).summarize("song", INPUT);
        assertEquals(Status.SUCCESS, result.status());
        assertEquals(List.of(2), result.sections().get(0).items().get(0).sourceIds());
        assertEquals("https://example.org/album", result.sources().get(0).url());
    }
    @Test void disabledNeverCallsProvider() {
        var off = AiOverviewSettings.from(Map.of());
        assertEquals(Status.DISABLED, new AiOverviewService(off, (q,s) -> {throw new AssertionError();})
                .summarize("song", INPUT).status());
    }
    @Test void insufficientDataNeverCallsProvider() {
        var service = new AiOverviewService(ON, (q,s) -> {throw new AssertionError();});
        assertEquals(Status.INSUFFICIENT_DATA, service.summarize("song", List.of()).status());
        assertEquals(Status.INSUFFICIENT_DATA, service.summarize(" ", INPUT).status());
    }
    @Test void rejectsInvalidCitationIds() {
        for (Object id : List.of(0,3,1.5,"1")) {
            var result = new AiOverviewService(ON, (q,s) -> answer(id)).summarize("song", INPUT);
            assertEquals(Status.INVALID_RESPONSE, result.status());
            assertTrue(result.sections().isEmpty());
        }
    }
    @Test void malformedOrUncitedResponseRejected() {
        assertEquals(Status.INVALID_RESPONSE, new AiOverviewService(ON, (q,s) -> Map.of())
                .summarize("song", INPUT).status());
        assertEquals(Status.INVALID_RESPONSE, new AiOverviewService(ON, (q,s) -> answer())
                .summarize("song", INPUT).status());
    }
    @Test void providerFailureDegradesWithoutThrowing() {
        assertEquals(Status.UNAVAILABLE, new AiOverviewService(ON, (q,s) -> {throw new IllegalStateException();})
                .summarize("song", INPUT).status());
    }
    @Test void timeoutDoesNotWaitForSlowProvider() {
        var settings = new AiOverviewSettings(true,"model",Duration.ofMillis(100));
        assertEquals(Status.TIMEOUT, new AiOverviewService(settings,(q,s) -> {
            Thread.sleep(10000); return answer(1);
        }).summarize("song",INPUT).status());
    }
    @Test void preservesOrderAndRejectsUnsafeOrDuplicateSources() {
        var inputs = List.of(INPUT.get(0), INPUT.get(0), new SearchInput("bad","javascript:alert(1)","x"),
                INPUT.get(1), new SearchInput("empty","https://example.net",""),
                new SearchInput("sixth","https://example.net/six","usable sixth source"));
        var sources = AiOverviewService.selectSources(inputs);
        assertEquals(List.of("Song","Album","sixth"), sources.stream().map(Source::title).toList());
        assertEquals(List.of(1,2,3), sources.stream().map(Source::id).toList());
    }
    @Test void boundsInputAndCallsOnce() {
        var calls = new AtomicInteger();
        var service = new AiOverviewService(ON, (q,s) -> {
            calls.incrementAndGet();
            assertEquals(200,q.codePointCount(0,q.length()));
            assertEquals(360,s.get(0).description().length());
            return answer(1);
        });
        assertEquals(Status.SUCCESS, service.summarize("a".repeat(300), List.of(
                new SearchInput("song","https://example.com","x".repeat(3000)))).status());
        assertEquals(1,calls.get());
    }
    @Test void cacheUsesExactEvidenceAndDoesNotCacheFailure() {
        var calls = new AtomicInteger();
        var service = new AiOverviewService(ON, (q,s) -> { calls.incrementAndGet(); return answer(1); });
        assertEquals(Status.SUCCESS, service.summarize("song", INPUT).status());
        assertEquals(Status.SUCCESS, service.summarize("song", INPUT).status());
        assertEquals(1,calls.get());
        service.summarize("song", List.of(new SearchInput("Song", "https://example.com/song", "Changed evidence")));
        assertEquals(2,calls.get());
        var failed = new AtomicInteger();
        var bad = new AiOverviewService(ON, (q,s) -> { failed.incrementAndGet(); return Map.of(); });
        bad.summarize("song", INPUT); bad.summarize("song", INPUT);
        assertEquals(2,failed.get());
    }
    @Test void sourceSelectionDeprioritizesObviousLowQualityAndCapsAtThree() {
        var rows = List.of(new SearchInput("第七次作業", "https://example.net/homework", "text"),
                new SearchInput("Short video", "https://www.douyin.com/a", "text"), INPUT.get(0), INPUT.get(1),
                new SearchInput("Music", "https://music.example/a", "text"));
        var sources = AiOverviewService.selectSources(rows);
        assertEquals(List.of("Song", "Album", "Music"), sources.stream().map(Source::title).toList());
    }
    @Test void rejectsOverbroadCitations() {
        var rows = new ArrayList<>(INPUT);
        rows.add(new SearchInput("Third", "https://example.net/third", "text"));
        assertEquals(Status.INVALID_RESPONSE, new AiOverviewService(ON, (q,s) -> answer(1,2,3)).summarize("song",rows).status());
    }
    @Test void unsupportedYearIsRejectedEvenIfAnotherSourceContainsIt() {
        var rows = List.of(new SearchInput("A", "https://example.com/a", "Released in 2000."),
                new SearchInput("B", "https://example.org/b", "Released in 2001."));
        var service = new AiOverviewService(ON, (q,s) -> Map.of("sections", List.of(Map.of("heading", "Music",
                "items", List.of(Map.of("text", "這張專輯於2001年發行。", "sourceIds", List.of(1)))))));
        assertEquals(Status.INVALID_RESPONSE, service.summarize("music", rows).status());
    }
    @Test void supportedYearSurvivesAndUnsupportedItemIsDropped() {
        var rows = List.of(new SearchInput("A", "https://example.com/a", "Released in 2000."));
        var service = new AiOverviewService(ON, (q,s) -> Map.of("sections", List.of(Map.of("heading", "Music",
                "items", List.of(Map.of("text", "這張專輯於2000年發行。", "sourceIds", List.of(1)),
                        Map.of("text", "這位歌手於2005年獲獎。", "sourceIds", List.of(1)))))));
        var result = service.summarize("music", rows);
        assertEquals(Status.SUCCESS, result.status());
        assertEquals(1, result.sections().get(0).items().size());
    }
    @Test void preservesWholeSentenceWhenClippingEvidence() {
        String first = "字".repeat(180) + "。";
        assertEquals(first, AiOverviewService.evidenceText(first + "後".repeat(300)));
    }
    @Test void englishOnlyOutputIsNotDisplayedOrCached() {
        var calls = new AtomicInteger();
        var service = new AiOverviewService(ON, (q,s) -> {
            calls.incrementAndGet();
            return Map.of("sections", List.of(Map.of("heading", "Music", "items", List.of(
                    Map.of("text", "Taylor Swift is an American singer.", "sourceIds", List.of(1))))));
        });
        assertEquals(Status.INVALID_RESPONSE, service.summarize("Taylor Swift", INPUT).status());
        assertEquals(Status.INVALID_RESPONSE, service.summarize("Taylor Swift", INPUT).status());
        assertEquals(2, calls.get());
    }
    @Test void commonSimplifiedPhrasesAreNormalizedAndLatinNamesPreserved() {
        var result = new AiOverviewService(ON, (q,s) -> Map.of("sections", List.of(
                Map.of("heading", "音乐", "items", List.of(Map.of("text",
                        "Taylor Swift 是美国创作歌手，发行音乐专辑。", "sourceIds", List.of(1)))))))
                .summarize("Taylor Swift", INPUT);
        assertEquals(Status.SUCCESS, result.status());
        assertEquals("Taylor Swift 是美國創作歌手，發行音樂專輯。", result.sections().get(0).items().get(0).text());
    }
    @Test void lowQualityIsExcludedEvenWhenNoAlternativeExists() {
        assertTrue(AiOverviewService.selectSources(List.of(
                new SearchInput("第七次作业", "https://example.org/a", "課堂內容"),
                new SearchInput("短片", "https://www.douyin.com/a", "內容"))).isEmpty());
    }
    @Test void sourceSelectionSkipsSameHostAndIdenticalEvidence() {
        var rows = List.of(new SearchInput("A", "https://en.wikipedia.org/wiki/A", "第一段音樂資料"),
                new SearchInput("B", "https://zh.wikipedia.org/wiki/A", "第二段音樂資料"),
                new SearchInput("C", "https://example.org/a", "第一段音樂資料。"),
                new SearchInput("D", "https://music.example/a?track=1", "第三段音樂資料"));
        var sources = AiOverviewService.selectSources(rows);
        assertEquals(List.of("A", "D"), sources.stream().map(Source::title).toList());
        assertTrue(sources.get(1).url().endsWith("?track=1"));
    }
    @Test void duplicateItemsAndUnsupportedHeadingsAreNotDisplayed() {
        var item = Map.of("text", "這是一份音樂錄音資料。", "sourceIds", List.of(1));
        var result = new AiOverviewService(ON, (q,s) -> Map.of("sections", List.of(
                Map.of("heading", "Unsupported 2050", "items", List.of(item, item)),
                Map.of("heading", "Another", "items", List.of(item))))) .summarize("music", INPUT);
        assertEquals(Status.SUCCESS, result.status());
        assertEquals(1, result.sections().size());
        assertEquals("重點摘要", result.sections().get(0).heading());
        assertEquals(1, result.sections().get(0).items().size());
    }
    @Test void cacheSeparatesRankingVersionsEvenWithIdenticalEvidence() {
        var calls = new AtomicInteger();
        var service = new AiOverviewService(ON, (q,s) -> { calls.incrementAndGet(); return answer(1); });
        assertEquals(Status.SUCCESS, service.summarize("song", "1.1", INPUT).status());
        assertEquals(Status.SUCCESS, service.summarize("song", "1.2", INPUT).status());
        assertEquals(Status.SUCCESS, service.summarize("song", "1.2", INPUT).status());
        assertEquals(Status.SUCCESS, service.summarize("song", "1.1", INPUT).status());
        assertEquals(2, calls.get());
    }
    @Test void prefersOtherEvidenceBeforeSharingPlatformsWithoutChangingRankWithinTier() {
        var rows = List.of(new SearchInput("Personal post", "https://www.facebook.com/music", "Personal post evidence"),
                INPUT.get(0), new SearchInput("Upload", "https://www.scribd.com/music", "Uploaded evidence"),
                INPUT.get(1), new SearchInput("Another post", "https://m.facebook.com/music", "Other social evidence"),
                new SearchInput("Sixth", "https://music.example/a", "Distinct sixth evidence"));
        var sources = AiOverviewService.selectSources(rows);
        assertEquals(List.of("Song", "Album", "Sixth"), sources.stream().map(Source::title).toList());
        assertEquals(List.of(1, 2, 3), sources.stream().map(Source::id).toList());
    }
    @Test void usesSharingPlatformOnlyAsBoundedFallbackAndGroupsSubdomains() {
        var rows = List.of(new SearchInput("First post", "https://www.facebook.com/a", "First post evidence"),
                new SearchInput("Second post", "https://m.facebook.com/b", "Second post evidence"),
                new SearchInput("Video", "https://www.youtube.com/a", "Video evidence"), INPUT.get(0));
        assertEquals(List.of("Song", "First post"), AiOverviewService.selectSources(rows).stream().map(Source::title).toList());
        assertEquals(List.of("First post", "Video"), AiOverviewService.selectSources(rows.subList(0, 3)).stream().map(Source::title).toList());
        var enough = new ArrayList<>(rows); enough.add(INPUT.get(1));
        assertEquals(List.of("Song", "Album"), AiOverviewService.selectSources(enough).stream().map(Source::title).toList());
    }
    @Test void doesNotTreatLookalikeDomainAsSharingPlatformAndLimitsWindowToTen() {
        var rows = new ArrayList<SearchInput>();
        rows.add(new SearchInput("Lookalike", "https://facebook.com.example.org/music", "Different host evidence"));
        rows.add(INPUT.get(0)); rows.add(INPUT.get(1));
        assertEquals(List.of("Lookalike", "Song", "Album"), AiOverviewService.selectSources(rows).stream().map(Source::title).toList());
        rows.clear();
        for (int i = 0; i < 10; i++) rows.add(new SearchInput("empty", "https://example.net/" + i, ""));
        rows.add(INPUT.get(0));
        assertTrue(AiOverviewService.selectSources(rows).isEmpty());
    }
}
