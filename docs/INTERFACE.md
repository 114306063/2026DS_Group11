# Interface Contract v1

狀態：共同開發基準提案；尚未實作。保持原分工及現有 API，待新契約通過測試再切換。若課程規定的計分法不同，優先依課程要求，更新此文件與測試後再改程式。

## Java 共用模型（E 建立）

所有模型位於 `com.example.moogle.model`；建議使用 Java 17 record（存取器如 `title()`），以下為統一欄位/型別，皆非 null，除明示例外。集合預設空 List、字串內容缺漏為空字串。URL 僅 http/https；分數 finite，可為負值，不是百分比。

```java
public record SearchCandidate(String title, String url, String description, int originalRank) {}
public record Keyword(String keyword, String category, int weight) {}
public record WebPage(String url, String title, String bodyText, List<String> links) {}
public record WebNode(WebPage page, List<WebNode> children) {}
public record SearchResult(String title, String url, String description,
    int originalRank, double pageScore, double siteScore, boolean partial) {}
```

`WebPage` 為成功取得的純文字頁；`WebNode` 根頁深度 0、children 不得有 null/cycle。`originalRank` 為 Tavily 回傳順序從 1 起算，去重後不重編號。`partial` 代表爬取未完整（含使用摘要 fallback、子頁失敗或截斷）。樹的傳遞另使用 `public record CrawlResult(WebNode root, boolean partial) {}`；根頁取不到時 `root` 可以是 null，E 以候選標題/摘要建立 fallback 根節點並標記 partial。API 直接回傳 List，勿另加 envelope。

## 方法契約
皆置於 `com.example.moogle.service`，公開方法如下；各自實作，避免循環依賴。

| 組員/類別 | 方法 | 行為 |
|---|---|---|
| A `TavilySearchService` | `List<SearchCandidate> searchCandidates(String query)` | 依 Tavily 順序取最多10筆；保留 content 為 description，網址去重；外部 API 失敗拋出明確例外；保留舊 `search(String)` 供舊 API 使用 |
| A `WebCrawler` | `CrawlResult crawl(String url)` | 建立有限、同 hostname 的 WebNode 樹；失敗回傳 root=null/partial=true，不影響其他候選 |
| B `KeywordService` | `List<Keyword> getKeywords(String query)` | 合併靜態 CSV 和核心詞，去除重複；資料缺失/格式錯誤拋明確例外 |
| C `PageRanker` | `double calculateScore(WebPage page, List<Keyword> keywords)` | 純計算，不讀網路/檔案，不修改輸入 |
| D `SiteRanker` | `double calculateTreeScore(WebNode root, List<Keyword> keywords)` | 呼叫 C 的評分，依樹結構遞迴聚合，不自行重寫詞頻公式 |
| E `Ranker` | `List<SearchResult> rank(String query)` | 搜尋、取詞、爬取、評分、排序；回傳 List |
| E `SearchController` | `GET /api/search/ranked?q=...` | 呼叫 rank，輸出排序後 JSON 陣列 |

`Ranker` 在根頁成功時使用該頁標題/正文評分；API title/description 保持候選顯示資訊。根頁失敗時使用 candidate.title / description 作為 WebPage 的 title/bodyText；description 空時 bodyText 空，不捏造內容。部分子頁不可用即忽略該頁，不給虛構分數。整體 API 失敗不可回傳假裝成功的空結果。

## 關鍵字與單頁計分（C / B）

- CSV 欄位固定 `keyword,category,weight`，UTF-8；忽略空白列、首行允許 BOM。保留現有 7 類與 -4..4 權重，不另寫死在程式。檢查 header、空關鍵字、非法整數、未知 category 或重複正規化字詞；報錯而非默默忽略。CSV 字詞需不含未轉義逗號；未支援複雜 CSV 時明確拒絕。
- 查詢 trim，空查詢由 E 擋下；B 對完整查詢及以空白分隔的詞產生 `core`、weight=5，重複正規化後只保留一項，core 優先於靜態同詞。單一無空白中文詞不切字。正規化用 NFKC、Locale.ROOT 小寫、連續空白合為一格。
- 文字比對：同樣正規化，英文/數字字詞使用 ASCII 字母數字底線邊界，中文用字串相符；以 literal 而非 regex 語意查找。單一關鍵字的命中不重疊，不同關鍵字各自計數（例：`song lyrics` 也能計入 `lyrics`）；不計 HTML tag、script/style、URL 本身。
- `pageScore = Σ weight × (3 × min(titleCount,5) + min(bodyCount,5))`。標題及正文各自 capped 5，保留負分，不標準化成 0–100、不在中途取整。這是可重現 v1 基準，權重/上限之後可共同調整。
- 例：keyword=`lyrics`、weight=4；標題出現一次、正文兩次，pageScore=20。若正文另有 dictionary 一次（-4），pageScore=16。

## 網站樹與 Site Ranking（A / D）

v1 暫定深度係數 0.5：`treeScore(node) = pageScore(node.page) + 0.5 × Σ treeScore(child)`。根頁深度0，孩子 0.5、孫頁 0.25；保留負分。最多深度2、每個節點最多3個子頁（含去重及失敗嘗試），每個候選最多10次抓取請求，按 HTML link 出現順序。相同 canonical URL 在每棵樹僅訪問一次；去 fragment、正規化 hostname/scheme 與預設 port，保留有意義的 query/path。外站連結不進樹；不同候選各自評分，不跨搜尋累積。

此計分偏向有較多相關子頁的網站，為課程樹聚合展示的初始方案，不宣稱已調校最佳。測試：root=10、child=8、grandchild=4，總分15；無孩子則等於根頁分數。

爬取限制：遵守 robots.txt 與網站存取規則，設定 timeout（連線3s、讀取5s）、回應大小上限1MiB、每次搜尋整體時間預算30s，達上限以 partial fallback 結束，不能讓請求無限等待。不要繞過登入、付費牆或反爬限制。限制 HTTP(S) 公開位址、每次 DNS/redirect 驗證並阻擋 loopback/private/link-local/metadata 及非預期 host；禁止跟隨未驗證 redirect。若不能安全抓取，直接 fallback。A/E 需實作上述安全限制；未完成前勿開放任意 URL 爬取到公網服務。

## 排序與 HTTP API（E）

新 endpoint：`GET /api/search/ranked?q=Taylor%20Swift`。維持舊 `/api/search` 直到 E 協調前端遷移。依 `siteScore` 降冪、同分依 `originalRank` 升冪；仍同分用 `url` 字典序升冪。前端必須保持陣列順序，顯示時最多四捨五入至小數2位，不影響排序。JSON 數字不是字串。

成功 HTTP 200（包括空結果 `[]`）：

```json
[
  {"title":"Example Lyrics","url":"https://example.com/song","description":"Demo result","originalRank":2,"pageScore":20.0,"siteScore":24.0,"partial":false},
  {"title":"Example Lyrics","url":"https://example.org/song","description":"Demo result","originalRank":1,"pageScore":16.0,"siteScore":16.0,"partial":true}
]
```

上述為假資料；正式結果不可將缺少分數偽裝成 0。空/缺少/超過200字元的 q 為 HTTP 400；上游搜尋不可用為 502（逾時 504）；本地資料/未預期錯誤為 500，錯誤 body 統一 `{"code":"SEARCH_FAILED","message":"搜尋失敗，請稍後再試。"}`。其他 code：`INVALID_QUERY`、`SEARCH_TIMEOUT`、`INTERNAL_ERROR`，訊息不含 key/stack trace。單頁失敗不等同全局失敗。若 Tavily 未設定或停用，新 API 回 503 `SEARCH_UNAVAILABLE`；測試以 mock/stub 呼叫，不要求外部網路。
