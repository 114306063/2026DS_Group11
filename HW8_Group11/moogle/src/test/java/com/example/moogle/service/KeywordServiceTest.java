package com.example.moogle.service;

import com.example.moogle.model.Keyword;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class KeywordServiceTest {
    private static final String HEADER = "keyword,category,weight\n";
    private static final String DATA = HEADER + "lyrics,music_specific,4\n"
            + "歌詞,music_specific,4\nSpotify,music_platform,2\ndictionary,non_music_specific,-4\n";

    private KeywordService service(String csv) {
        return new KeywordService(() -> new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void loadsUtf8BomAndBlankRows() {
        var result = service("\uFEFF" + DATA + "\n  \n").getKeywords("BTS");
        assertTrue(result.contains(new Keyword("歌詞", "music_specific", 4)));
        assertTrue(result.contains(new Keyword("dictionary", "non_music_specific", -4)));
        assertTrue(result.contains(new Keyword("spotify", "music_platform", 2)));
    }

    @Test
    void generatesFullQueryAndTokensWithNormalization() {
        var result = service(DATA).getKeywords("  Ｔａｙｌｏｒ\t SWIFT　Swift  ");
        assertEquals(Set.of("taylor swift swift", "taylor", "swift"), coreTerms(result));
        assertTrue(result.stream().filter(k -> k.category().equals("core")).allMatch(k -> k.weight() == 5));
    }

    @Test
    void coreOverridesStaticWithoutDuplicates() {
        var result = service(DATA).getKeywords(" ＬＹＲＩＣＳ lyrics ");
        assertEquals(1L, result.stream().filter(k -> k.keyword().equals("lyrics")).count());
        assertTrue(result.contains(new Keyword("lyrics", "core", 5)));
        assertFalse(result.contains(new Keyword("lyrics", "music_specific", 4)));
    }

    @Test
    void chineseWithoutSpacesIsNotSplit() {
        assertEquals(Set.of("周杰倫"), coreTerms(service(DATA).getKeywords("周杰倫")));
        assertEquals(Set.of("周杰倫 歌詞", "周杰倫", "歌詞"), coreTerms(service(DATA).getKeywords("周杰倫 歌詞")));
    }

    @Test
    void queriesAreIsolatedAndOutputIsImmutable() {
        var subject = service(DATA);
        var first = subject.getKeywords("lyrics");
        var second = subject.getKeywords("BTS");
        assertTrue(first.contains(new Keyword("lyrics", "core", 5)));
        assertTrue(second.contains(new Keyword("lyrics", "music_specific", 4)));
        assertFalse(coreTerms(second).contains("lyrics"));
        assertThrows(UnsupportedOperationException.class, () -> first.clear());
    }

    @Test
    void rejectsInvalidCsvWithUsefulErrors() {
        for (String csv : List.of("wrong,category,weight\n", HEADER,
                HEADER + ",music_specific,4\n", HEADER + "song,unknown,4\n",
                HEADER + "song,music_specific,abc\n", HEADER + "song,music_specific,5\n",
                HEADER + "song,music_specific,-5\n", HEADER + "song,music_specific\n",
                HEADER + "\"song, lyrics\",music_specific,4\n",
                DATA + "ＬＹＲＩＣＳ,music_specific,4\n")) {
            var error = assertThrows(IllegalStateException.class, () -> service(csv).getKeywords("BTS"));
            assertTrue(error.getMessage().contains("line"));
        }
    }

    @Test
    void rejectsMissingResourceAndBlankQuery() {
        assertThrows(IllegalStateException.class, () -> new KeywordService(() -> null).getKeywords("BTS"));
        assertThrows(IllegalArgumentException.class, () -> service(DATA).getKeywords("　\t"));
        assertThrows(IllegalArgumentException.class, () -> service(DATA).getKeywords(null));
    }

    @Test
    void suffixesAreOrderedAndImmutable() {
        assertEquals(List.of("歌詞", "專輯", "歌手", "演唱會", "MV", "吉他譜"),
                KeywordService.RELATED_SEARCH_SUFFIXES);
        assertThrows(UnsupportedOperationException.class, () -> KeywordService.RELATED_SEARCH_SUFFIXES.clear());
    }
        @Test
    void loadsPackagedProductionKeywords() {
        KeywordService subject = new KeywordService();

        List<Keyword> result = subject.getKeywords("Taylor Swift");

        assertTrue(result.contains(
                new Keyword("lyrics", "music_specific", 4)));

        assertTrue(result.contains(
                new Keyword("歌詞", "music_specific", 4)));

        assertTrue(result.contains(
                new Keyword("dictionary", "non_music_specific", -4)));

        assertTrue(result.contains(
                new Keyword("taylor swift", "core", 5)));

        assertTrue(result.contains(
                new Keyword("taylor", "core", 5)));

        assertTrue(result.contains(
                new Keyword("swift", "core", 5)));

        assertEquals(result.size(),
                result.stream()
                        .map(Keyword::keyword)
                        .distinct()
                        .count());
    }
        // ===== Moogle v1.2: Query Expansion =====

    @Test
    void expandsKnownAmbiguousQueries() {
        KeywordService subject = new KeywordService();

        assertEquals("Queen music band",
                subject.planQuery("Queen").searchQuery());

        assertEquals("Lemon song music",
                subject.planQuery("Lemon").searchQuery());

        assertEquals("五月天 樂團 歌曲",
                subject.planQuery("五月天").searchQuery());

        assertEquals("Oasis music band",
                subject.planQuery("Oasis").searchQuery());
    }

    @Test
    void expandsExactHomonymsOnlyAndKeepsOriginalQuery() {
        var subject = new KeywordService();
        var plan = subject.planQuery("ＢＯＳＴＯＮ");
        assertEquals("ＢＯＳＴＯＮ", plan.originalQuery());
        assertEquals("ＢＯＳＴＯＮ rock band", plan.searchQuery());
        assertEquals("The   National indie rock band",
                subject.planQuery("The   National").searchQuery());
        assertEquals("動力火車 演唱組合 歌曲", subject.planQuery("動力火車").searchQuery());
        assertEquals("动力火车 演唱组合 歌曲", subject.planQuery("动力火车").searchQuery());

        assertEquals("Garbage alternative rock band", subject.planQuery("Garbage").searchQuery());
        assertEquals("Texas Scottish pop rock band", subject.planQuery("Texas").searchQuery());
        assertEquals("Yellow Coldplay song", subject.planQuery("Yellow").searchQuery());
        assertEquals("Numb Linkin Park song", subject.planQuery("Numb").searchQuery());
        assertEquals("無印良品 光良 品冠 歌曲", subject.planQuery("無印良品").searchQuery());
        assertEquals("童话 光良 歌曲", subject.planQuery("童话").searchQuery());
        for (String query : List.of("garbage collection", "Texas weather", "Yellow lyrics", "無印良品 門市")) {
            assertEquals(query, subject.planQuery(query).searchQuery());
        }

        for (String query : List.of("Boston tourism", "Chicago weather", "Tool box",
                "The Police lyrics", "告五人 歌詞", "Apple")) {
            assertEquals(query, subject.planQuery(query).searchQuery());
        }
    }

    @Test
    void disambiguatesWuBaiAndOtherMandarinMusicQueries() {
        var subject = new KeywordService();
        var plan = subject.planQuery("伍佰");
        assertEquals("伍佰", plan.originalQuery());
        assertEquals("伍佰 China Blue 歌手", plan.searchQuery());
        assertEquals("挪威的森林 伍佰 歌曲", subject.planQuery("挪威的森林").searchQuery());
        assertEquals("唐朝 中國 搖滾樂隊 歌曲", subject.planQuery("唐朝").searchQuery());
        assertEquals("红孩儿 台湾 演唱组合 歌曲", subject.planQuery("红孩儿").searchQuery());

        for (String query : List.of("五百", "伍佰 歌手", "伍佰(歌手)", "伍佰 演唱會",
                "挪威的森林 村上春樹", "唐朝 歷史", "黑豹 電影")) {
            assertEquals(query, subject.planQuery(query).searchQuery());
        }
    }

    @Test
    void preservesOriginalQueryAndSpelling() {
        KeywordService subject = new KeywordService();

        var plan = subject.planQuery("ＱＵＥＥＮ");

        assertEquals("ＱＵＥＥＮ", plan.originalQuery());
        assertEquals("ＱＵＥＥＮ music band",
                plan.searchQuery());
    }

    @Test
    void doesNotRepeatExistingMusicIntent() {
        KeywordService subject = new KeywordService();

        for (String query : List.of(
                "Queen music band",
                "Queen songs",
                "五月天 歌詞",
                "五月天歌曲",
                "Taylor Swift lyrics",
                "Lemon song music")) {

            assertEquals(query,
                    subject.planQuery(query).searchQuery());
        }
    }

    @Test
    void leavesUnknownQueriesUnchanged() {
        KeywordService subject = new KeywordService();

        assertEquals("Unknown Artist",
                subject.planQuery("Unknown Artist")
                        .searchQuery());

        assertEquals("bandwidth",
                subject.planQuery("bandwidth")
                        .searchQuery());
    }

    @Test
    void respectsExpandedQueryLengthLimit() {
        KeywordService subject = new KeywordService();

        String query = "The" + " ".repeat(190) + "Beatles";

        assertEquals(query,
                subject.planQuery(query).searchQuery());
    }

    @Test
    void queryPlanningDoesNotReadCsv() {
        KeywordService subject = new KeywordService(() -> {
            throw new AssertionError(
                    "Query planning must not perform I/O");
        });

        assertEquals("Queen music band",
                subject.planQuery("Queen").searchQuery());
    }

    // ===== Moogle v1.2: Ranking Keywords =====

    @Test
    void separatesPhrasesTokensAndMusicTerms() {
        KeywordService subject = new KeywordService();

        var result =
                subject.getRankingKeywords("Taylor Swift");

        assertEquals(List.of("taylor swift"),
                result.queryPhrases());

        assertEquals(List.of("taylor", "swift"),
                result.queryTokens());

        assertTrue(result.musicTerms().contains(
                new Keyword("lyrics", "music_specific", 4)));

        assertTrue(result.musicTerms().contains(
                new Keyword("dictionary",
                        "non_music_specific", -4)));
    }

    @Test
    void filtersNaturalLanguageStopWords() {
        KeywordService subject = new KeywordService();

        var result = subject.getRankingKeywords(
                "What is the best song by Taylor Swift");

        assertEquals(
                List.of("what is the best song by taylor swift"),
                result.queryPhrases());

        assertEquals(
                List.of("song", "taylor", "swift"),
                result.queryTokens());
    }

    @Test
    void preservesCompleteArtistNames() {
        KeywordService subject = new KeywordService();

        var beatles =
                subject.getRankingKeywords("The Beatles");

        assertEquals(List.of("the beatles"),
                beatles.queryPhrases());

        assertEquals(List.of("beatles"),
                beatles.queryTokens());

        var monsters = subject.getRankingKeywords(
                "Of Monsters and Men");

        assertEquals(List.of("of monsters and men"),
                monsters.queryPhrases());

        assertEquals(List.of("monsters", "men"),
                monsters.queryTokens());
    }

    @Test
    void preservesAllStopWordQueries() {
        KeywordService subject = new KeywordService();

        var result = subject.getRankingKeywords("The Of");

        assertTrue(result.queryPhrases().isEmpty());

        assertEquals(List.of("the of"),
                result.queryTokens());
    }

    @Test
    void normalizesAndDeduplicatesTokensInOrder() {
        KeywordService subject = new KeywordService();

        var result = subject.getRankingKeywords(
                "Ｔａｙｌｏｒ\u3000Swift\tTAYLOR");

        assertEquals(List.of("taylor swift taylor"),
                result.queryPhrases());

        assertEquals(List.of("taylor", "swift"),
                result.queryTokens());
    }

    @Test
    void excludesDuplicateQueryTermsFromMusicTerms() {
        KeywordService subject = new KeywordService();

        var result =
                subject.getRankingKeywords("Taylor Swift lyrics");

        assertTrue(result.queryTokens().contains("lyrics"));

        assertTrue(result.musicTerms().stream()
                .noneMatch(k -> k.keyword().equals("lyrics")));

        assertTrue(result.musicTerms().contains(
                new Keyword("歌詞", "music_specific", 4)));

        assertTrue(result.musicTerms().contains(
                new Keyword("dictionary",
                        "non_music_specific", -4)));
    }

    @Test
    void expansionTermsDoNotBecomeRankingTokens() {
        KeywordService subject = new KeywordService();

        var plan = subject.planQuery("Queen");

        var result = subject.getRankingKeywords(
                plan.originalQuery());

        assertEquals("Queen music band", plan.searchQuery());

        assertEquals(List.of("queen"), result.queryTokens());

        assertTrue(result.queryPhrases().isEmpty());
    }

    // ===== Moogle v1.2: Unicode and Special Names =====

    @Test
    void preservesUnsegmentedMultilingualNames() {
        KeywordService subject = new KeywordService();

        for (String name : List.of(
                "五月天",
                "周杰倫",
                "宇多田ヒカル",
                "米津玄師",
                "방탄소년단")) {

            var result = subject.getRankingKeywords(name);

            assertEquals(List.of(name),
                    result.queryTokens());

            assertTrue(result.queryPhrases().isEmpty());
        }
    }

    @Test
    void preservesSpecialCharactersInArtistNames() {
        KeywordService subject = new KeywordService();

        assertEquals(List.of("ac/dc"),
                subject.getRankingKeywords("AC/DC")
                        .queryTokens());

        assertEquals(List.of("p!nk"),
                subject.getRankingKeywords("P!nk")
                        .queryTokens());

        assertEquals(List.of("!!!"),
                subject.getRankingKeywords("!!!")
                        .queryTokens());

        assertEquals(List.of("will.i.am"),
                subject.getRankingKeywords("will.i.am")
                        .queryTokens());
    }

    @Test
    void rejectsBlankQueriesInNewMethods() {
        KeywordService subject = new KeywordService();

        assertThrows(IllegalArgumentException.class,
                () -> subject.planQuery("   "));

        assertThrows(IllegalArgumentException.class,
                () -> subject.planQuery(null));

        assertThrows(IllegalArgumentException.class,
                () -> subject.getRankingKeywords("   "));

        assertThrows(IllegalArgumentException.class,
                () -> subject.getRankingKeywords(null));
    }
        // ===== Moogle v1.2: Artist Alias Expansion =====

    @Test
    void expandsTraditionalAndSimplifiedArtistNames() {
        KeywordService subject = new KeywordService();

        assertEquals("周杰倫 Jay Chou 音樂",
                subject.planQuery("周杰倫")
                        .searchQuery());

        assertEquals("周杰伦 周杰倫 Jay Chou 音樂",
                subject.planQuery("周杰伦")
                        .searchQuery());

        assertEquals("林俊杰 林俊傑 JJ Lin 音樂",
                subject.planQuery("林俊杰")
                        .searchQuery());

        assertEquals("邓紫棋 鄧紫棋 G.E.M. 音樂",
                subject.planQuery("邓紫棋")
                        .searchQuery());
    }

    @Test
    void expandsEnglishArtistAliases() {
        KeywordService subject = new KeywordService();

        assertEquals("Jay Chou 周杰倫 music",
                subject.planQuery("Jay Chou")
                        .searchQuery());

        assertEquals("SNSD Girls' Generation music",
                subject.planQuery("SNSD")
                        .searchQuery());

        assertEquals("BTS 防彈少年團 music",
                subject.planQuery("BTS")
                        .searchQuery());
    }

    @Test
    void expandsJapaneseAndKoreanArtistAliases() {
        KeywordService subject = new KeywordService();

        assertEquals("宇多田ヒカル Hikaru Utada music",
                subject.planQuery("宇多田ヒカル")
                        .searchQuery());

        assertEquals("방탄소년단 BTS music",
                subject.planQuery("방탄소년단")
                        .searchQuery());

        assertEquals("소녀시대 SNSD music",
                subject.planQuery("소녀시대")
                        .searchQuery());

        assertEquals("블랙핑크 BLACKPINK music",
                subject.planQuery("블랙핑크")
                        .searchQuery());
    }

    @Test
    void normalizesAliasLookupWithoutChangingOriginal() {
        KeywordService subject = new KeywordService();

        var plan = subject.planQuery("ＢＴＳ");

        assertEquals("ＢＴＳ", plan.originalQuery());

        assertEquals("ＢＴＳ 防彈少年團 music",
                plan.searchQuery());

        assertEquals("jay chou 周杰倫 music",
                subject.planQuery("jay chou")
                        .searchQuery());
    }

    @Test
    void preservesExplicitMusicIntentForAliases() {
        KeywordService subject = new KeywordService();

        for (String query : List.of(
                "周杰倫 歌詞",
                "周杰伦 歌曲",
                "BTS songs",
                "SNSD music",
                "방탄소년단 노래",
                "宇多田ヒカル 音楽")) {

            assertEquals(query,
                    subject.planQuery(query).searchQuery());
        }
    }

    @Test
    void aliasExpansionIsNotRepeated() {
        KeywordService subject = new KeywordService();

        var first = subject.planQuery("SNSD");

        var second = subject.planQuery(
                first.searchQuery());

        assertEquals(first.searchQuery(),
                second.searchQuery());
    }

    @Test
    void aliasExpansionDoesNotChangeRankingInput() {
        KeywordService subject = new KeywordService();

        var plan = subject.planQuery("周杰伦");

        var result = subject.getRankingKeywords(
                plan.originalQuery());

        assertEquals("周杰伦",
                plan.originalQuery());

        assertEquals(List.of("周杰伦"),
                result.queryTokens());

        assertTrue(result.queryPhrases().isEmpty());

        assertFalse(result.queryTokens()
                .contains("周杰倫"));

        assertFalse(result.queryTokens()
                .contains("jay chou"));
    }

    @Test
    void aliasExpansionDoesNotReadCsv() {
        KeywordService subject = new KeywordService(() -> {
            throw new AssertionError(
                    "Alias expansion must not perform I/O");
        });

        assertEquals("BTS 防彈少年團 music",
                subject.planQuery("BTS")
                        .searchQuery());
    }
    private Set<String> coreTerms(List<Keyword> keywords) {
        return keywords.stream().filter(k -> k.category().equals("core"))
                .map(Keyword::keyword).collect(Collectors.toSet());
    }
}
