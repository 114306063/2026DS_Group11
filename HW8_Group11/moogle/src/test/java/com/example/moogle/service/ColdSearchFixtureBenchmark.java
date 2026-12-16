package com.example.moogle.service;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.example.moogle.SearchSettings;
import com.example.moogle.controller.SearchController;
import com.example.moogle.model.*;
import jakarta.servlet.Filter;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** Opt-in benchmark. Run with -Dtest=ColdSearchFixtureBenchmark. */
class ColdSearchFixtureBenchmark {
  @Test void benchmark() throws Exception {
    var constructor = Class.forName("com.example.moogle.controller.RankedSearchCompletionFilter").getDeclaredConstructor();
    constructor.setAccessible(true);
    String[] queries={"Queen","Oasis","周杰倫","宇多田ヒカル","AC/DC","Catfish and the Bottlemen","Bohemian Rhapsody Queen"};
    var metrics = new TreeMap<String, Long>();
    var root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    var appender = new AppenderBase<ILoggingEvent>() {
      @Override protected void append(ILoggingEvent event) {
        var pairs = event.getKeyValuePairs();
        if(pairs==null)return;
        var fields = new HashMap<String,Object>();
        pairs.forEach(pair -> fields.put(pair.key,pair.value));
        switch(event.getMessage()) {
          case "ranked_stage" -> put(fields.get("stage").toString(), fields.get("elapsedMicros"));
          case "crawler_batch_finished" -> {
             put("root",fields.get("rootMicros"));put("child",fields.get("childMicros"));
             put("deadline", Boolean.TRUE.equals(fields.get("deadlineExceeded"))?1:0);
             put("capacity", Boolean.TRUE.equals(fields.get("capacityRejected"))?1:0);
          }
          case "ranked_http_finished" -> {put("http",fields.get("elapsedMs"));put("write",fields.get("serializeAndWriteMs"));}
          case "crawler_stop" -> metrics.merge("reason_"+fields.get("reason"),((Number)fields.get("count")).longValue(),Long::sum);
          case "ranked_cache_miss" -> metrics.merge("miss",1L,Long::sum);
          default -> {}
        }
      }
      private void put(String key,Object value){if(value instanceof Number n)metrics.put(key,n.longValue());}
    };
    appender.start();root.addAppender(appender);
    try {
      for(int round=-1;round<3;round++){
        for(int index=0;index<queries.length;index++){
          String q=queries[index]; metrics.clear();
          var calls = new AtomicInteger();
          var csvReads = new AtomicInteger();
          var keywords = new KeywordService(()->{csvReads.incrementAndGet();return KeywordService.class.getResourceAsStream("/data/music_keywords.csv");});
          var search=mock(TavilySearchService.class);
          var rows=new ArrayList<SearchCandidate>();
          for(int i=1;i<=9;i++)rows.add(new SearchCandidate(i==9?"Settings":q+" | Freddie Mercury", "https://site"+i+".example/", i==9?"":q+" performed rock music. Album recording with Freddie Mercury.",i));
          when(search.searchCandidates(anyString(),anyLong())).thenAnswer(call->{calls.incrementAndGet();Thread.sleep(25);return rows;});
          var bodies = ("Music news and cultural background. International history and instruments. ".repeat(34) + q + " appears in the rock album. 歌曲 專輯 歌手。");
          var crawler=new WebCrawler((uri, deadline)->{
            String path=uri.getPath();
            if(path.equals("/robots.txt"))return reply(404,"");
            int n=Integer.parseInt(uri.getHost().substring(4,5));
            try{Thread.sleep(n%3==1?80:8);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new java.io.InterruptedIOException();}
            if((n>=8&&path.equals("/"))||(n==2&&path.equals("/child")))return reply(403,"");
            return reply(200,"<html><head><title>"+q+" Music</title></head><body><p>"+bodies+"</p>"+(path.equals("/")?"<a href='/child'>Track notes</a>":"")+"</body></html>");
          },System::nanoTime);
          var cfg=new SearchSettings(30000,new SearchSettings.Crawl(3,8,32),new SearchSettings.Cache(100,600));
          var controller=new SearchController(search,Optional.of(keywords),Optional.of(crawler),
              Optional.of(new SiteRanker(new PageRanker())),new TagService(),new SearchHistoryService(),cfg,true,"fixture");
          var mvc=MockMvcBuilders.standaloneSetup(controller).addFilters((Filter)constructor.newInstance()).build();
          var response=mvc.perform(get("/api/search/ranked").param("q",q).param("version","1.2")).andReturn().getResponse();
          assertEquals(200, response.getStatus());
          assertEquals(1, calls.get());
          assertEquals(1L, metrics.get("miss"));
          var resultRows = JsonMapper.builder().build().readTree(response.getContentAsByteArray());
          var counts = new TreeMap<String, Integer>();
          for (var row : resultRows) {
            counts.merge(row.get("rankSource").asText(), 1, Integer::sum);
            if (row.get("partial").asBoolean()) counts.merge("partial", 1, Integer::sum);
          }
          assertEquals(Map.of("WEB", 7, "SUMMARY", 1, "ORIGINAL", 1, "partial", 3), counts);
          String digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(response.getContentAsByteArray()));
          String related=response.getHeader("X-Moogle-Related-Keywords");
          if(round>=0)System.out.println("COLD_FIXTURE "+index+" "+round+" "+digest+" "+related+" "+csvReads.get()+" "+metrics);
        }
      }
    } finally {root.detachAppender(appender);appender.stop();}
  }

  @Test void returnsWhenTheAbsoluteDeadlineExpires() {
    var interrupted = new java.util.concurrent.CountDownLatch(1);
    var slow = new WebCrawler((uri, deadline) -> {
      try {
        Thread.sleep(2000);
        return reply(200, "<title>Should never arrive</title>");
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        interrupted.countDown();
        throw new java.io.InterruptedIOException();
      }
    }, System::nanoTime);
    var rows = List.of(new SearchCandidate("Queen", "https://slow.example/", "", 1));
    long start = System.nanoTime();
    var result = slow.crawlCandidates(rows, start + TimeUnit.MILLISECONDS.toNanos(250));
    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    assertTrue(result.deadlineExceeded());
    assertFalse(result.capacityRejected());
    assertTrue(result.results().get(0).partial());
    try {
      assertTrue(interrupted.await(2, TimeUnit.SECONDS), "claimed running fetch was not interrupted");
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      fail(failure);
    }
    System.out.println("COLD_DEADLINE elapsedMs=" + elapsedMs);
  }

  private static WebCrawler.Reply reply(int status,String body) {
    return new WebCrawler.Reply(status,"text/html","",body.getBytes(StandardCharsets.UTF_8));
  }
}
