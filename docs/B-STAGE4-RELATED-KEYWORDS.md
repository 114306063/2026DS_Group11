# 階段四：從高排名網站推導相關關鍵字（B）

基準：main `1e4e6e515d06b196c77c0bce477cee00d600f480`。本次只新增 B 的純計算服務、測試與本文件；未修改其他組員的模組。以下接線是給 E 的提案，並非已完成的 HTTP 功能。

## 核心介面（Java 17）

```java
import com.example.moogle.service.RelatedKeywordService;

var extractor = new RelatedKeywordService();
List<String> related = extractor.extract(originalQuery, rankedResults);
```

`rankedResults` 是既有 `List<RankedSearchResult>`，必須保持 E 最終排序後的陣列順序，不能使用 Tavily 原始排名。方法不修改輸入、不保存跨查詢狀態、不呼叫網路、不依賴 AI、不讀 CSV，也不重新評分。回傳不可變的 `List<String>`，最多 8 筆，素材不足可以回空。

可選進階介面：

```java
List<String> related = extractor.extract(originalQuery, rankedResults, rootTextByUrl, 8);
```

`rootTextByUrl` 為伺服器端已取得的 `Map<String,String>`，key 必須是 ranked candidate 的 URL，value 為對應已取得的 `WebPage.bodyText()`；有非空正文時取代上游摘要，否則使用 `SearchResult.description()`。請勿用瀏覽器任意提交的正文，亦不要把正文回傳給前端。若不想變動 Cache DTO，先用兩參數介面即可完成標題／摘要推導。正文進階模式若啟用，應在 cache miss 時利用 `Ranker` 已有的 candidates、CrawlBatch 和最終排序結果做關鍵字萃取，並由 E 將萃取結果與快取／共享工作一起保存；cache hit 不可再次爬取。URL 重複時必須對應到實際採用的候選及 crawl，不能把任意樹配給其他網站。

## 演算法

1. 僅使用最終排名前 5 個陣列位置；同一 hostname（忽略 www.）只採最前一筆，無效 URL 略過，不用第六筆補位。子網域未做 public suffix 註冊網域合併。保留原順位位置決定權重，不把 ORIGINAL 當正式分數。若前五筆含 ORIGINAL，仍可使用其文字；沒有文字則不產生關鍵字。
2. 每個標題、正文／摘要最多取前 6000 個 UTF-16 code units（避免截斷 surrogate pair）；NFKC、大小寫與空白正規化。移除 URL、簡單 HTML tag；輸入仍視為不可信純文字。
3. 英文單詞、連續大寫開頭詞組、引號／書名號內名稱、JDK BreakIterator 東亞文字分詞。移除常見停用詞、完全相同的原查詢／查詢 token、中文查詢的部分詞與過長或不合法候選。保留原始來源中出現的顯示字形，不翻譯、不生成新字詞。這是啟發式，不是完整中日韓實體辨識或同義詞系統。
4. HashMap 統計每欄出現次數及跨站累積分數，HashSet 去重欄位聯集、hostname 與同位置的詞組。每站對一候選最多計一次跨站次數。標題採是否命中，正文詞頻最多 5 次。
5. 排名加權：`score(k) = Σ [(6-i)/5 × (3*T_ki + min(F_ki,5))] + 2*D_k + P_k`，i 為最終排名 1..5；T 為標題命中 0/1；F 為正文／摘要詞頻；D 為不同 hostname 數；P 為含空白詞組加 1.5，其他為 0。此分數僅用於關鍵字，與 C/D 網站排名分數無關。
6. PriorityQueue 為容量 K（最多 8）的 min heap，掃過不同候選並留下 Top-K；同分先比較跨站數降冪，再以正規化字典序升冪。最後排序 heap 內容以固定順序回傳。HashMap 統計平均 O(T)，heap O(U log K)，空間 O(U+K)，T 為萃取的候選出現次數、U 為不同候選數。文字掃描與 JDK 分詞另計，輸入長度與網站數已有上限；不是對任意正規表示式執行時間的嚴格線性保證。

## E 最小接線提案（請 E 確認）

目前 `SearchController.ranked()` 的 v1.2 分支呼叫 `service.rankV12(query, completion -> RankedSearchCompletionFilter.onCompletion(request, completion))`，回傳排序陣列；`suggestions(q)` 另讀搜尋歷史並加固定後綴。不能只把本模組放入 repo 就宣稱階段四完成。

最快且不更動共用 JSON 陣列的方案：E 在 ranked v1.2 的 ResponseEntity 建立前取得實際 results，呼叫兩參數 `extract(query, results)`。將字串 List 序列化為 UTF-8 JSON 再 Base64 URL-safe 編碼（無 padding），以新增的 `X-Moogle-Related-Keywords` 回應標頭傳遞。這樣 cache hit 時同樣能用已快取排名陣列重新做有界純計算，無需新快取、無需重搜，原 ranked JSON 及 AI `X-Moogle-AI-Search-Id` 不變。此標頭名稱與編碼是提案，須由 E 統一實作，未於本 PR 建立。

前端在確認 response.ok 及現行 request/signal 未過時後讀取該標頭，用 base64url 解碼、TextDecoder UTF-8、JSON.parse 驗證為最多 8 個非空字串。只用 textContent 渲染，點擊用既有 doSearch，不執行字串為 HTML/JS。若解碼或萃取失敗，不應使一般搜尋失敗。動態 related 與 history 分區，依既有合計 8 筆契約去重，但要預留動態相關詞的位置（例如最多 2 筆 history、其餘 related，須 E 確認契約）。舊固定後綴可保留在舊版模式或獨立「一般搜尋建議」，不能冒充從網站推導的結果；素材不足顯示無動態相關詞。避免舊 suggestions 回應蓋掉動態 related。若 E 改用既有 suggestions API 接線，需以本次排名回應的識別碼／Session 和版本綁定，而非全域 query map 或前端任意素材，並確保 cache hit、同查詢併發及不同 session 都能正確取用。兩種方案選其一。

接線驗收：
- 真實上游搜尋 Queen、周杰倫、爵士樂入門等，保存當次前五筆 title/description 的簡短證據；核對顯示詞確實來自當次素材。不可預先填固定答案。
- Cache hit 後動態相關詞正常，沒有額外 Tavily 或爬蟲呼叫；AI 關閉仍正常。
- 空結果、純停用詞、搜尋錯誤、快速換查詢、手機畫面正常。
- D 確認輸出只依最終排序及真實素材，無重新排序、無變更 DFS；C 新評分政策若改變最終順序，應用新順序計算。保留正式分、摘要備援及未評分的區別。

## 測試及限制

本包新增 12 個 JUnit 測試，涵蓋英文名詞與作品、最終排名、前五限制、同主機去重、跨站統計、正文及摘要備援、東亞文字、正規化、相同查詢不同素材、Top-K 與同分、空資料、URL/HTML 與長度界線。製作環境使用 JDK 21 的 `javac --release 17` 編譯實際模型與服務；JUnit/Jackson annotation 使用最小測試替身，以反射執行同一測試方法，12/12 通過。這不是正式 Maven/JUnit 執行。完整 Maven、Java 17 CI、E 接線與真人搜尋皆待驗收。多語言分詞、來源雜訊及候選相關性仍需實際抽查，不保證每次產生藝人名或歌名。
