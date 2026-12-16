# Interface Contract v1.2（提案）

基準為 main `79d882915276cd72881967459ae1c0d641143f79`。PR #14、#15、#16 已合併。#15 的三組實搜共 8/28 筆可評分。#16 確認自我及重複連結會占用子頁額度，且停止原因目前不可區分。本文件定義目標，部署中的 v1.1 行為與既有端點繼續運作。各檔案權責及遷移順序見 [平行開發](PARALLEL_DEVELOPMENT.md)。

## Java 17 方法契約

服務在 `com.example.moogle.service`，共用 record 在 `com.example.moogle.model`。新增方法可與舊方法並存，各自實作；完成整合前不更換現行服務呼叫。

| 負責 | 新增方法 | 契約 |
|---|---|---|
| B | `KeywordService.planQuery(String originalQuery): QueryPlan` | 無網路或 I/O，為 A 產生唯一上游查詢字串。 |
| B | `KeywordService.getRankingKeywords(String originalQuery): RankingKeywords` | 只用原始查詢和既有 CSV。保留 `getKeywords(String)` 作 v1.1 原始分數的輸入。 |
| A | `TavilySearchService.searchCandidates(String searchQuery, long deadlineNanos): List<SearchCandidate>` | 只接 B 產生的搜尋字串，單一 Tavily 請求，保留現有逾時／狀態契約和舊方法。 |
| A | `WebCrawler.crawlCandidates(List<SearchCandidate> candidates, long deadlineNanos): CrawlBatch` | results 與輸入等長且按輸入順序回傳；無法在期限內取得根頁的項目為 `CrawlResult(null, true)`。保留兩個 `crawl` 方法。 |
| C | `PageRanker.scorePage(WebPage page, List<Keyword> legacyKeywords, RankingKeywords keywords): PageRelevance` | 回傳 v1.1 原始分與新版分數；保留 `calculateScore`。 |
| C | `PageRanker.scoreSummary(String title, String description, RankingKeywords keywords): Optional<PageRelevance>` | 純計算，空內容、缺乏查詢關聯時回 `Optional.empty()`；有回值時 `legacyPageScore=null`。 |
| D | `SiteRanker.scoreRankedTree(WebNode root, Function<WebPage, PageRelevance> pageScorer): RankedSiteScore` | 呼叫注入的評分函式，每節點一次；保留舊 `calculateTreeScore` 及 `scoreTree`。 |
| D | `TagService.getRankedTags(String url, boolean scored, boolean partial, List<SubPageScore> subPages): List<String>` | 使用 v1.2 標籤語意；保留 v1.1 的 `getTags`。 |

E 負責組合及排序。D 只依賴共用模型和解析度固定的函式回值，測試可傳入 lambda；正式由 E 傳入 C 的評分方法。B、C、D 皆不呼叫 Tavily 或爬蟲。

## Query Expansion

E 驗證並 trim 使用者輸入，交給 B 產生 `QueryPlan(originalQuery, searchQuery)`。原始查詢維持原字形，只用於兩版關鍵字、評分、歷史與畫面；A 只將 `searchQuery` 傳給 Tavily，保留原始候選順位。B 使用可測的規則及已知實體對照，先判斷是否已有獨立音樂意圖詞，例如 music、band、歌詞、歌曲、樂團、專輯、演唱會，再針對有對照且語意不足的查詢最多追加一次。規則比對用 NFKC、Locale.ROOT 小寫及空白折疊；輸出保留原字形。沒有規則、已有語境，或擴展後超過 200 個 code point 時，`searchQuery=originalQuery`。例如 Queen → Queen music band、五月天 → 五月天 樂團 歌曲；Queen music band、五月天 歌詞維持原字串。不能用擴展詞計分。同一項未命中合併或快取的搜尋至多一次 Tavily 請求，空結果、失敗或低相關均不自動重搜。

## 關鍵字、單頁評分與網站樹

B 保留 UTF-8 `keyword,category,weight` 和既有七類、-4..4 驗證。舊 `getKeywords` 的完整查詢、拆詞及 core=5 規則不變。新 `RankingKeywords` 分三個有序且各自去重的集合：

- `queryPhrases`：去除首尾空白並折疊空白後的完整原始查詢。單一實質詞只列在 `queryTokens`。完整詞組至少包含一個非停用詞。
- `queryTokens`：以 Unicode 空白分隔的實質詞；連續中文不切字。B 管理有版本的停用詞規則，移除獨立的功能詞（初始例：the、a、of、的）。使用者輸入全是停用詞時，保留正規化後的完整輸入為一個 query token，以免查詢完全失去訊號。
- `musicTerms`：音樂語境詞與負向詞由靜態 CSV 供給。正權重是音樂線索，負權重是非音樂線索，零權重不影響分數。與完整查詢或 query token 完全相同的正規化詞從本集合排除。查詢中明確指定的「歌曲」等通用詞仍是查詢詞；只因擴展加入的詞不變成查詢詞。

C 沿用 v1.1 的 literal、ASCII 英文數字詞邊界及中文子字串比對規則。NFKC、Locale.ROOT 小寫、Unicode 空白折疊。只讀標題和純文字正文，排除 HTML 標籤、script/style 與網址。每欄先按詞組長度降冪、再按詞組字典序找不重疊位置，標記已命中詞組的範圍，token 在該欄其餘範圍找命中。因此同一出現位置不重複給完整詞組及拆詞加分；另一處獨立命中仍計入。單頁計算如下：

1. **Query Relevance Q（0–1）**：每詞組權重 2、每 token 權重 1。每詞在各欄僅計是否命中，`Q = Σ w × (3 × titleHit + bodyHit) / (4 × Σ w)`。分母為零時回 0。
2. **Music Relevance M（−1 至 1）**：用靜態音樂詞的 v1.1 命中倍率與各欄最多 5 次，得有號原始值 `R = Σ weight × (3 × min(titleCount,5) + min(bodyCount,5))`，再以 `M = R / (20 + abs(R))` 正規化。不同音樂詞各自比對，保留負分。常數 20 讓一個權重 4 的詞達到 5 次正文命中時得到 0.5，避免因語料長度或本批候選改變尺度。
3. **共同尺度**：`relevanceScore = 100 × (0.70 × Q + 0.30 × M)`，範圍 −30 至 100；計算中不取整。保留 `queryMatched`（有 query 詞組或 token 命中）和 `keywordMatched`（有查詢詞或非零權重音樂詞命中）。沒有命中與正負分相抵均可得 0，靠 `keywordMatched` 區分。
4. **舊分回歸**：`legacyPageScore` 由原 `calculateScore(page, legacyKeywords)` 等價產生。D 對根與子樹以舊 DFS 公式 `S = P + 0.5 × Σ childS` 聚合，回既有 `SiteScore`，保留負值、前序子頁及個別原始分。新版網站相關度以同一樹做 `Σ(0.5^depth × relevanceScore) / Σ(0.5^depth)`，保有共同尺度，沒有子頁時等於根頁。只使用實際抓到的頁。
5. **校準**：70/30、飽和常數 20 是可重現的初始提案，未證實是最佳設定。先用固定網站樹及標註的歧義、長短查詢比較現行排序與新版前五名；一起檢查非音樂負訊號和摘要反超是否合理。常數隨評分版本由 C 單一管理，變更前更新契約、測試向量與 E 的 cache 版本。

## 摘要備援和最終排序

C 對 Tavily 標題和摘要分別使用同一單頁計分的標題及正文路徑。摘要缺失仍可用非空標題；兩者空或沒有查詢命中時回空值。原始 Tavily 順位只作同分條件。供應商額外相關分目前未進 `SearchCandidate`，本版不混用；日後若需要，另行校準並更新契約。摘要中有查詢命中即可用備援分，音樂負向訊號仍保留。

| rankSource | 條件 | rankScore | 正式欄位 |
|---|---|---|---|
| WEB | 根頁與可用樹已完成評分 | 網站相關度加權平均 | `scored=true`，`pageScore/siteScore` 為 v1.1 原始分，`fallbackScore=null`。 |
| SUMMARY | 無正式分但 C 有摘要或標題分 | `fallbackScore = min(raw, 0.75 × raw)`，raw 為摘要相關度，正分折減、負分保留 | `scored=false`，`pageScore/siteScore=null`，`subPages=[]`。 |
| ORIGINAL | 無正式分也無相關摘要或標題 | `rankScore=null`、`fallbackScore=null` | 同 SUMMARY。 |

有 `rankScore` 的候選混合降冪排列；分數相等時 WEB 優先，再依 `originalRank` 升冪、URL 字典序升冪。排序使用未取整分數，視 ±0 相等。ORIGINAL 最後，依原始順位和 URL。摘要可排在較低的正式分之前；若全部未正式評分，仍依 SUMMARY 分數排序，全部沒有分數才維持原始順位。摘要永不建立假樹、假子頁或正式網站分數。單筆正式評分例外只影響該候選；保留原爬取狀態，摘要評分例外則退至 ORIGINAL。CSV 損毀仍回 500，上游停用、失敗、逾時仍為 503／502／504，正常空集合仍回 200 []。

## 爬蟲、partial 與診斷

A 先以 canonical URL 去除已選過或正在走訪的連結，再扣每節點的子頁嘗試額度。根深度 0、最大深度 2，每節點最多選 3 個不同子頁，每候選最多 10 個 HTTP 請求（含 robots 與 redirect）。外站或不符合既定範圍的連結直接略過。已選定的頁即使失敗仍占一次子頁嘗試。正常碰到這些數量與深度限制只代表搜尋範圍，`partial` 不因此變 true。

根頁不可用、已選定的頁或必要 robots 驗證失敗、連線或讀取逾時、候選尚未開始或已選工作因全局期限無法完成，均為 `partial=true`。期限檢查若與正常裁剪重疊，只對仍屬於計畫內的工作標記逾時。正常跳過重複、自我與外站連結不算失敗。若正式評分失敗，E 保留 A 提供的 partial。

A 在後端輸出結構化事件，每個候選可依原因彙總。欄位為 `requestId`（不透明識別值，由框架請求上下文或 A 的批次產生，並行時需傳遞）、`originalRank`、`host`、`stage`（ROBOTS／ROOT／CHILD）、`depth`、`reason`、`count`，只有可取得時記 `httpStatus`。完成後彙總 `requests` 與 `partial`。不記錄查詢、完整 URL 或其 query、頁面內容、密鑰和使用者資料。正常裁剪記 DEBUG，抓取停止原因記可取樣的 INFO。相同一件失敗只記一個主要原因，避免雙重計數。

| reason | 判斷 | 對 partial 的影響 |
|---|---|---|
| ROBOTS_DENIED | 已成功取回或使用可信規則，規則拒絕 | true |
| ROBOTS_UNAVAILABLE | robots 回非可接受狀態或內容，無法安全判定；原本 404／410 仍按無限制處理 | true |
| DNS_FAILED | DNS 失敗或無可用公開位址 | true |
| RESPONSE_TOO_LARGE | 超過 1 MiB（包括傳輸端回報大小上限） | true |
| HTTP_ERROR | 目標頁狀態或媒體類型不合契約，可附實際 HTTP 狀態 | true |
| TIMEOUT | 單次連線或讀取達上限，且整體時間尚有剩餘 | true |
| DEADLINE_EXCEEDED | 共用時間到期，有計畫內項目未進行或未完成 | true |
| DEPTH_LIMIT | 正常超出最大深度而略過 | 不影響 |
| PAGE_LIMIT | 正常達到單節點子頁額度或單站請求上限；可附 scope | 不影響 |
| CAPACITY_REJECTED | 全服抓取佇列滿而拒絕計畫內候選 | true |
| POLICY_BLOCKED / FETCH_FAILED | 既有安全拒絕，或非上列的 I/O／解析失敗 | 已選定項目失敗時 true |

若已確認具體的 DNS、大小、個別或全局逾時，即使發生在 robots 階段也使用具體原因及 ROBOTS stage。若傳輸層沒有足夠資訊，一般 I/O 使用 FETCH_FAILED。既有 SSRF、公開位址 DNS 驗證與連線綁定、robots fail-closed、每跳 redirect 驗證、同 hostname、連線 3 秒、讀取 5 秒及回應大小限制皆保留。診斷只在後端，不加公開欄位。

## 網域標籤

B 維持 `data/music_sites.csv` 為 UTF-8 `host,tag`，分類為歌詞網站、串流平台、音樂百科。新增或更改的每個網域在 B 的 PR 附分類理由，可附公開來源。D 以小寫主機完全相等或點邊界子網域比對；相似前綴或尾碼不足以匹配。未評分仍可加網域標籤。網域資料缺失或無效依既有行為只略過網域標籤並記警告。排序與去重沿用歌詞網站、串流平台、音樂百科、完整度標籤，最多 3 個。

v1.2 把「內容完整」改為「爬取範圍內成功」，只在 `scored=true`、`partial=false` 且至少一個實際子頁的原始分大於 0 時加入。即使正常深度或頁數剪裁仍可加入，文字只描述設定範圍的成功。舊端點沿用舊標籤字串，前端依 API 標籤呈現。

## 效能與請求生命週期

E 從第一個有效、未命中快取的請求進入搜尋工作起，以單調時鐘建立共用 30 秒 deadline，將絕對 `deadlineNanos` 傳到 A 的 Tavily 和爬取方法。排隊、連線、重導及讀取計入期限；過期不再發請求。上游還沒取得候選就到期回 504，已取得候選則保留完成的樹，未完成候選標 partial，再對已就緒資料做有界的 CPU 評分和序列化，不另延長 I/O 預算。附加到既有工作的請求共用工作期限，不延長。A 的跨執行緒結果只允許完整快照，不修改已交付的樹。

A 執行根頁優先的雙階段。第一階段依候選原始順序排根頁並保留每站 robots、visited 及請求計數。所有根頁嘗試有結果或總期限用完後，第二階段只對已取得的根頁排子頁任務；站內保持原 HTML 順序與 DFS，結果按候選原順序收集。初始同一搜尋最多 3 個活躍候選，整台服務最多 8 個活躍抓取工作，固定大小 thread pool 和有界等待佇列（預設 32），全服限制跨查詢共用。不得用 common pool 放行網路操作。佇列內工作只等到共用期限；本版佇列滿時立即拒絕該候選的網路工作，標 partial 並記 `CAPACITY_REJECTED`，不另排無界佇列。上游 Tavily 獨立受上游逾時及合併限制，不佔爬蟲 worker。

E 擁有請求合併與 LRU cache，同進程共用，工作失敗後在 finally 移除 in-flight 項目。Cache key 為排序版本、評分設定版本及原始查詢的 NFKC／Locale.ROOT／空白正規化字串。合併前須確認 QueryPlan 的搜尋字串亦正規化相等；將其納入 key 可避免有差異的擴展計畫誤共用。查詢文字的個別顯示和歷史使用各 HTTP 請求自己的原始字串。最近使用順序 LRU 100 筆，TTL 10 分鐘，自成功完成開始計時，讀取不延長。可快取正常 HTTP 200（包含 `[]` 及按站點政策正常產生的部分結果），不快取 API 錯誤、取消、資源排隊拒絕或全局期限耗盡產生的結果。A 以 CrawlBatch 的 deadlineExceeded、capacityRejected 旗標回報是否有計畫內工作因此未完成；旗標不得進公開 JSON。快取存放不可變結果。

前端 E 用 AbortController 取消上一個 fetch，另保留 request id 防止慢回應覆蓋。單一訂閱者離開不取消共用工作；工作到期終止，若最後一位訂閱者離開，只有在伺服器能可靠觀察斷線時才取消。若不能觀察，最多跑到工作期限。每一個成功完成的 ranked HTTP 請求（含空結果、快取命中及共用工作每個成功訂閱者）各計一次歷史；可觀察的取消、錯誤、建議詞查詢不得計次。

E 在 Spring Boot 設定集中命名 `moogle.search.deadline-ms=30000`、`moogle.search.crawl.per-query=3`、`moogle.search.crawl.global-workers=8`、`moogle.search.crawl.queue-capacity=32`、`moogle.search.cache.capacity=100`、`moogle.search.cache.ttl-seconds=600`。本次文件定義預設值，實作 PR 再註冊並驗證範圍。排名公式常數由 C 單點，網站爬取安全及樹限制由 A 單點，前端不得複製伺服器限制。

## DTO 與 API 相容性

現有欄位及舊方法維持原型別與原用途。以下規則是 v1.2 生效時的契約，模型骨架不改現行 HTTP JSON。

| 模型 | 欄位與相容性 |
|---|---|
| SearchCandidate | `title,url,description:String`，title/description 缺值使用空字串，url 為必要的 HTTP(S)；`originalRank:int` ≥ 1。四欄不變，不加上游分數。 |
| Keyword | `keyword,category:String` 非空；`weight:int`，靜態 −4..4，舊 core=5。三欄不變，新查詢權重由 Q 公式定義。 |
| WebPage | `url,title,bodyText:String`，url 必要，title/bodyText 缺值用空字串；`links:List<String>` 預設空。 |
| WebNode | `page:WebPage` 必要，`children:List<WebNode>` 預設空且無 null 或環。 |
| CrawlResult | `root:WebNode` 只有根頁不可用時為 null；`partial:boolean` 依新版定義。無 API 診斷欄位。 |
| SiteScore | `rootPageScore,siteScore:double` 有限、可為負，均為舊分；`subPages:List<SubPageScore>` 預設空。 |
| SubPageScore | `title,url:String`，title 缺值為空，url 必要；`depth:int` ≥ 1；`pageScore:double` 有限、可為負。 |
| SearchResult | `title,url,description,originalRank` 同 SearchCandidate；`pageScore,siteScore:Double` 只有 scored 時存在，否則均 null；`partial,scored:boolean`；`tags:List<String>` 預設空，至多 3；`subPages:List<SubPageScore>` 預設空，未評分必空。舊 7／10 參數建構子保留。 |
| CrawlBatch | `results:List<CrawlResult>` 必要、不可變、對應原輸入；`deadlineExceeded,capacityRejected:boolean` 只供 E 的快取判斷，預設 false。 |
| QueryPlan | `originalQuery,searchQuery:String` 必要、經驗證、最多 200 個 code point；沒有擴展時兩者相同。 |
| RankingKeywords | `queryPhrases,queryTokens:List<String>`、`musicTerms:List<Keyword>`，各預設空、不可變、元素非 null。 |
| PageRelevance | `legacyPageScore:Double` 正式頁有限且非 null、摘要為 null；`queryRelevance,musicRelevance,relevanceScore:double` 範圍見公式；`queryMatched,keywordMatched:boolean`。 |
| RankedSiteScore | `formalScore:SiteScore` 必要；`relevanceScore:double` 有限且沿用共同尺度；`keywordMatched:boolean` 任一正式頁命中即 true。 |

v1.2 先用 `GET /api/search/ranked?q=...&version=1.2` 自願啟用。舊 `/api/search`、無 version 的 v1.1 ranked、`/api/search/suggestions` 維持現行格式。v1.2 在 SearchResult 新增四個回應欄位，由 E 在正式接線 PR 加上，舊回應省略這四欄：

- `rankSource:String` 必為 WEB、SUMMARY 或 ORIGINAL，沒有預設來源。
- `rankScore:Double` 共同尺度的排序分，ORIGINAL 為 null。
- `fallbackScore:Double` 只有 SUMMARY 為有限數值，其餘 null。
- `keywordMatched:Boolean` WEB 取網站任一頁是否命中，SUMMARY 取摘要評分命中，ORIGINAL 為 null。

v1.2 維持 HTTP 陣列、400／500／502／503／504 及既有錯誤代碼。前端保留陣列順序，舊欄位用於顯示正式分數，標示 SUMMARY 為摘要備援、ORIGINAL 為未評分，絕不把 `rankScore` 當正式網站總分。顯示可四捨五入至小數兩位。具體 JSON 見 [v1.2 fixture](fixtures/ranked-results-v1.2.json)，其中每個鍵的值為一個獨立的 HTTP 陣列範例，包含部分正式頁、摘要反超、正式命中零分、無命中零分、全部未正式評分及全無分數。

## v1.1 回歸基準

- 舊頁分 `Σ weight × (3 × min(titleCount,5) + min(bodyCount,5))`，同一詞不重疊，不同詞各自計數，保留負分。舊網站總分用同一 DFS 深度衰減，未評分一律排最後。沿用 [v1.1 fixture](fixtures/ranked-results.json) 與原有測試。
- 建議詞仍用 `GET /api/search/suggestions?q=...`，history 和 related 合計 8 筆、先歷史再固定後綴、正規化去重。歷史只存查詢與次數，最多 500 個不同詞、重啟清空，原有次數與文字排序及顯示方式不變。
- `music_keywords.csv` 與 `music_sites.csv` 沿用 Maven classpath 打包。首頁切換、公開部署與 v1.2 效能功能的啟用均在相應驗收後另行處理。

## 階段四 v1.2 回應標頭

v1.2 ranked 回應可附加 X-Moogle-Related-Keywords，其值採 UTF-8 JSON 字串陣列的無 padding Base64 URL-safe 編碼。使用 B 的兩參數介面及當次最終排名結果，cache hit 沿用同批候選。空結果、素材不足或萃取失敗時省略標頭。舊 ranked JSON 與 AI 快照標頭維持相容。

頁面建議詞合計最多八筆。「相關關鍵字」至多六筆。「你可能還想搜...」先顯示最多兩筆近期熱門搜尋，再由固定後綴填補剩餘空位。前端依正規化文字跨區去重。
