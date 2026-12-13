# Interface Contract v1.1

v1.1 為 A–E 的實作基準。排名預覽支援 v1.1 的未評分候選、子頁分數、標籤及搜尋歷史。相關搜尋使用 B 的後綴清單，網域標籤使用打包的網站 CSV。首頁在真人端到端驗收後再切換。未列變更的既有規則沿用。

## Java 共用模型（E 建立）

所有模型位於 `com.example.moogle.model`；建議使用 Java 17 record（存取器如 `title()`），以下為統一欄位/型別，皆非 null，除明示例外。集合預設空 List、字串內容缺漏為空字串。URL 僅 http/https；分數 finite，可為負值，不是百分比。

```java
public record SearchCandidate(String title, String url, String description, int originalRank) {}
public record Keyword(String keyword, String category, int weight) {}
public record WebPage(String url, String title, String bodyText, List<String> links) {}
public record WebNode(WebPage page, List<WebNode> children) {}
public record SubPageScore(String title, String url, int depth, double pageScore) {}
public record SiteScore(double rootPageScore, double siteScore, List<SubPageScore> subPages) {}
public record SearchResult(String title, String url, String description,
    int originalRank, Double pageScore, Double siteScore, boolean partial,
    boolean scored, List<String> tags, List<SubPageScore> subPages) {}
```

`WebPage` 為成功取得的純文字頁；`WebNode` 根頁深度 0、children 不得有 null/cycle。`originalRank` 為 Tavily 回傳順序從 1 起算，去重後不重編號。`partial` 代表爬取未完整（含使用摘要 fallback、子頁失敗或截斷）。樹的傳遞另使用 `public record CrawlResult(WebNode root, boolean partial) {}`；根頁取不到時 `root` 可以是 null。排名 API 直接回傳 List，勿另加 envelope。

`scored=true` 時兩項分數都是有限數字。未評分時兩項分數在 JSON 中都是 `null`，且 `subPages=[]`。根頁不列入子頁清單，子頁深度從 1 起算。

## 方法契約
服務皆置於 `com.example.moogle.service`。依下列方法串接，避免循環依賴。

| 組員/類別 | 方法 | 行為 |
|---|---|---|
| A `TavilySearchService` | `List<SearchCandidate> searchCandidates(String query)` | 依 Tavily 順序取最多10筆；保留 content 為 description，網址去重；外部 API 失敗拋出明確例外；保留舊 `search(String)` 供舊 API 使用 |
| A `WebCrawler` | `CrawlResult crawl(String url)` | 建立有限、同 hostname 的 WebNode 樹；失敗回傳 root=null/partial=true，不影響其他候選 |
| A `WebCrawler` | `CrawlResult crawl(String url, long deadline)` | 同 package 的 Ranker 可傳入以 `System.nanoTime()` 建立的絕對期限。所有候選共用一個期限；保留單參數方法 |
| B `KeywordService` | `List<Keyword> getKeywords(String query)` | 合併靜態 CSV 和核心詞，去除重複；資料缺失/格式錯誤拋明確例外 |
| C `PageRanker` | `double calculateScore(WebPage page, List<Keyword> keywords)` | 純計算，不讀網路/檔案，不修改輸入 |
| D `SiteRanker` | `double calculateTreeScore(WebNode root, List<Keyword> keywords)` | 呼叫 C 的評分，依樹結構遞迴聚合，不自行重寫詞頻公式 |
| D `SiteRanker` | `SiteScore scoreTree(WebNode root, List<Keyword> keywords)` | 一次走訪計算根頁、整站及各子頁分數。子頁依樹的深度優先前序，不含根頁。保留 `calculateTreeScore` |
| D `TagService` | `List<String> getTags(String url, boolean scored, boolean partial, List<SubPageScore> subPages)` | 依下方固定規則產生標籤，B 提供網域資料 |
| C `SearchHistoryService` | `void record(String query)`、`List<String> suggestions(String query, int limit)` | 以記憶體統計查詢並查找歷史建議詞 |
| E `Ranker` | `List<SearchResult> rank(String query)` | 搜尋、取詞、爬取、評分、排序；回傳 List |
| E `SearchController` | `GET /api/search/ranked?q=...` | 呼叫 rank，輸出排序後 JSON 陣列 |

`Ranker` 使用 `scoreTree` 的根頁及整站分數，保留候選的標題與摘要作為顯示資訊。子頁失敗時，若根頁與可用子樹仍可評分，回 `scored=true`、`partial=true`。根頁無法取得或單一候選的爬取、評分發生錯誤時，保留原始候選並標為 `scored=false`，其餘候選繼續處理。根頁失敗時不以摘要補評分；爬取未完成標 `partial=true`，單純評分錯誤保留原 `partial`。關鍵字資料載入錯誤仍回 500。

## 關鍵字與單頁計分（C / B）

- CSV 欄位固定 `keyword,category,weight`，UTF-8；忽略空白列、首行允許 BOM。保留現有 7 類與 -4..4 權重，不另寫死在程式。檢查 header、空關鍵字、非法整數、未知 category 或重複正規化字詞；報錯而非默默忽略。CSV 字詞需不含未轉義逗號；未支援複雜 CSV 時明確拒絕。
- 查詢 trim，空查詢由 E 擋下；B 對完整查詢及以空白分隔的詞產生 `core`、weight=5，重複正規化後只保留一項，core 優先於靜態同詞。單一無空白中文詞不切字。正規化用 NFKC、Locale.ROOT 小寫、連續空白合為一格。
- 文字比對：同樣正規化，英文/數字字詞使用 ASCII 字母數字底線邊界，中文用字串相符；以 literal 而非 regex 語意查找。單一關鍵字的命中不重疊，不同關鍵字各自計數（例：`song lyrics` 也能計入 `lyrics`）；不計 HTML tag、script/style、URL 本身。
- `pageScore = Σ weight × (3 × min(titleCount,5) + min(bodyCount,5))`。標題及正文各自 capped 5，保留負分，不標準化成 0–100、不在中途取整。這是可重現 v1 基準，權重/上限之後可共同調整。
- 例：keyword=`lyrics`、weight=4；標題出現一次、正文兩次，pageScore=20。若正文另有 dictionary 一次（-4），pageScore=16。

## 網站樹與 Site Ranking（A / D）

v1 暫定深度係數 0.5：`treeScore(node) = pageScore(node.page) + 0.5 × Σ treeScore(child)`。根頁深度0，孩子 0.5、孫頁 0.25；保留負分。最多深度2、每個節點最多3個子頁（含去重及失敗嘗試），每個候選最多10次抓取請求，按 HTML link 出現順序。相同 canonical URL 在每棵樹僅訪問一次；去 fragment、正規化 hostname/scheme 與預設 port，保留有意義的 query/path。外站連結不進樹；不同候選各自評分，不跨搜尋累積。

此計分偏向有較多相關子頁的網站，為課程樹聚合展示的初始方案，不宣稱已調校最佳。測試：root=10、child=8、grandchild=4，總分15；無孩子則等於根頁分數。

爬取限制：遵守 robots.txt 與網站存取規則，設定 timeout（連線3s、讀取5s）、回應大小上限1MiB、每次搜尋整體時間預算30s，達上限依爬取結果標為部分完成或未評分，不能讓請求無限等待。不要繞過登入、付費牆或反爬限制。限制 HTTP(S) 公開位址、每次 DNS/redirect 驗證並阻擋 loopback/private/link-local/metadata 及非預期 host；禁止跟隨未驗證 redirect。若不能安全抓取根頁，回未評分的原始候選。A/E 需實作上述安全限制；未完成前勿開放任意 URL 爬取到公網服務。

## 排序與 HTTP API（E）

新 endpoint：`GET /api/search/ranked?q=Taylor%20Swift`。維持舊 `/api/search` 直到 E 協調前端遷移。有評分的候選依 `siteScore` 降冪、同分依 `originalRank` 升冪，仍同分用 `url` 字典序升冪。未評分候選排在所有已評分結果之後，依 `originalRank`、`url` 升冪。前端必須保持陣列順序，顯示時最多四捨五入至小數2位，不影響排序。JSON 數字不是字串。

成功 HTTP 200（包括空結果 `[]`）：

```json
[
  {"title":"Example Lyrics","url":"https://example.com/song","description":"Mock: highest site score","originalRank":2,"pageScore":20,"siteScore":24,"partial":false,"scored":true,"tags":["內容完整"],"subPages":[{"title":"Example track","url":"https://example.com/track","depth":1,"pageScore":8}]},
  {"title":"Example Lyrics","url":"https://example.org/song","description":"Mock: same title, different URL","originalRank":1,"pageScore":16,"siteScore":16,"partial":true,"scored":true,"tags":[],"subPages":[]},
  {"title":"Example Album","url":"https://example.net/album","description":"Mock: tied site score, later original rank","originalRank":3,"pageScore":14,"siteScore":16,"partial":false,"scored":true,"tags":["內容完整"],"subPages":[{"title":"Example track","url":"https://example.net/track","depth":1,"pageScore":4}]},
  {"title":"Example Live","url":"https://example.edu/live","description":"Mock: unavailable root","originalRank":4,"pageScore":null,"siteScore":null,"partial":true,"scored":false,"tags":[],"subPages":[]}
]
```

上述為假資料；正式結果不可將缺少分數偽裝成 0。空/缺少/超過200字元的 q 為 HTTP 400；上游搜尋不可用為 502（逾時 504）；本地資料/未預期錯誤為 500，錯誤 body 統一 `{"code":"SEARCH_FAILED","message":"搜尋失敗，請稍後再試。"}`。其他 code：`INVALID_QUERY`、`SEARCH_TIMEOUT`、`INTERNAL_ERROR`，訊息不含 key/stack trace。單頁失敗不等同全局失敗。若 Tavily 未設定或停用，新 API 回 503 `SEARCH_UNAVAILABLE`；測試以 mock/stub 呼叫，不要求外部網路。

## 建議詞 API（C / B / E）

`GET /api/search/suggestions?q=...` 使用 ranked API 的查詢驗證規則。回 HTTP 200 與 `{"history":[],"related":[]}` 格式，兩個字串陣列合計最多 8 筆，先取 history，再用 related 補足。排除與當前查詢相同的詞，並跨兩組去重。比對與去重採 NFKC、Locale.ROOT 小寫及空白正規化，畫面保留查詢文字。

- `history` 使用成功完成並回傳 HTTP 200 的 ranked 查詢（含空結果）。找出正規化後包含目前查詢的其他查詢，依次數降冪，同分依正規化文字升冪。只存查詢文字與次數，不存 IP 或身分，最多 500 個正規化不同的詞，重啟清空。滿額時保留既有統計，不再新增不同的詞。查建議詞不會計次。
- `related` 依 B 提供的順序補上固定後綴，初版為「歌詞、專輯、歌手、演唱會、MV、吉他譜」。在查詢與後綴間加一個空格。
- 前端把 history 標成「近期熱門搜尋」、related 標成「相關搜尋」。ranked 回 `200 []` 時顯示相關搜尋與換詞提示，上游回 502、503、504 時顯示可重試訊息。

## 標籤與呈現（D / B / E）

B 提供 UTF-8 `data/music_sites.csv`，欄位為 `host,tag`。網址 host 與清單相同或為其子網域時，套用「歌詞網站」、「串流平台」或「音樂百科」。以小寫 host 比對，子網域須以點為邊界。已評分、非 partial 且至少一個子頁分數大於 0 時，加上「內容完整」。依上述標籤順序去重後取前 3 個。未評分的候選仍可有網域標籤。

前端主卡顯示「網站總分」，子頁顯示「此頁分數」，保留 API 順序。子頁預設顯示前 3 個並可展開，標籤使用文字。未評分的候選在畫面上標示「未評分」並隱藏分數。可選的個人搜尋紀錄只存瀏覽器 `localStorage` 最近 10 筆，不傳後端。
