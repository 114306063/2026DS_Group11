# 測試與整合驗收

以下列出共用驗收案例。各 PR 應記錄實際執行的測試與尚待接入的模組。

## 環境與啟動

Repository root 下：

```powershell
cd HW8_Group11/moogle
java -version
.\mvnw.cmd -version
.\mvnw.cmd test
.\mvnw.cmd spring-boot:run
```

macOS/Linux 用 `./mvnw` 取代 `.\mvnw.cmd`（若無執行權限使用 `sh mvnw`）。使用專案設定的 Java 17。開啟 http://localhost:8080/（若配置不同以啟動 log 為準）。實際查詢前 E 應完成環境變數設定；勿在群組或 commit 貼 API key。離線單元測試需使用 mock，不依賴 API key 或網路。Maven dependency 下載仍需正常環境。

## 必測案例

| 模組 | 案例 | 預期 |
|---|---|---|
| A | 同標題不同網址、同 URL 重複 | 保留前者兩筆；相同 URL 保留第一次 |
| A | 搜尋上游失敗 | 例外傳至 E；不得偽裝成空結果成功 |
| A | 網頁超時/403/非 HTML/不安全 URL | 安全中止；保留可用子樹或回傳缺少根頁的部分結果 |
| A | 循環連結、外站、超過深度/頁數 | 不重複、不越界、有限時間 |
| B | UTF-8 中英詞、BOM、CSV 無效列/重複 | 正常資料可解析；錯誤明確回報 |
| B | query 與 CSV 同詞、重複 query | core +5 優先且只保留一個正規化詞 |
| C | lyrics +4，title=1，body=2 | 20 |
| C | 加 dictionary -4 一次 | 16 |
| C | lyrics +4，title=0，body=9 | 20（cap 5） |
| C | `song` 與 `songs`；大小寫、中文 | 英文邊界；大小寫不敏感；中文子字串 |
| C | 無命中或全負分 | 0 或負分，不截成0 |
| D | root10、child8、grandchild4 | 15 |
| D | 根10、兩個孩子8及-4 | 12 |
| D | 無孩子 | 等於根頁分數 |
| E | fixture 排序、同分原始排名 | siteScore 降冪；originalRank 升冪；同名不合併 |
| E | 空/缺少/過長 query | 400；不呼叫 Tavily |
| E | 無結果、上游失敗、停用 | 200 []、502/504、503，各不相同 |
| E | 根頁失敗及子頁失敗 | 根頁缺失時保留未評分候選；子頁缺失但仍可評分時保留部分結果 |
| E | 兩次不同查詢連續執行 | 資料互不污染 |
| E | UI 載入/錯誤/空結果、快慢請求 | 正確狀態；只有最新查詢可更新畫面 |
| E | 320px、480px、桌面；鍵盤 | 無水平溢出、可操作、保留 focus |
| E | 惡意 HTML 或 javascript URL | 不執行、不插入外部 HTML、不建立不安全連結 |

## v1.1 驗收清單

| 模組 | 案例 | 預期 |
|---|---|---|
| D / E | 根頁 10、子頁 8、孫頁 4 | 根頁分數 10，網站總分 15；子頁分數依前序為 8、4，深度 1、2；清單不含根頁 |
| D / E | 已知網域、合法子網域與相似網域 | 合法主機匹配網站標籤；`fakeexample.com` 不匹配 `example.com` |
| D / E | 內容完整條件與標籤上限 | 已評分、非 partial 且至少一筆子頁分數大於 0 才有「內容完整」；依契約順序去重並最多回 3 個 |
| E | 根頁失敗、爬取或評分例外 | 保留候選標題、網址與摘要；`scored=false`、兩項分數為 JSON `null`、`subPages=[]`；評分錯誤保留原 partial |
| E | 混合負分、同分及未評分候選 | 所有已評分結果在前，依 siteScore 降冪；同分比 originalRank、再比 URL。未評分結果依 originalRank、URL 排在最後 |
| E | 部分子頁失敗、關鍵字 CSV 損毀 | 可評分的部分結果保留 `scored=true`、`partial=true`；CSV 損毀仍回 HTTP 500 |
| C / E | 歷史次數、正規化、上限 | 只統計上游成功的 ranked 查詢含空結果；查建議詞不計次。依次數與正規化文字排序，不超過 500 個不同詞，重啟清空 |
| B / C / E | 建議詞來源、去重與驗證 | history、related 分開，依契約去重、排除原查詢並合計最多 8 筆；空或過長查詢回 400 |
| E | 空結果與上游錯誤 | 200 [] 顯示相關搜尋及換詞提示；502、503、504 顯示可重試訊息 |
| E | 子頁、標籤與快慢請求 | 預設前三個子頁，可展開並保留順序；分數欄位標示清楚；標籤為文字；過時的結果或建議詞不得覆蓋新查詢 |
| E | 不可信子頁連結與文字 | 子頁標題與標籤以純文字呈現，只建立 HTTP(S) 連結 |

## 關鍵字與網站 CSV 打包驗收

在 `HW8_Group11/moogle` 執行 `mvnw.cmd package`（macOS/Linux 可用 `./mvnw package`）。測試會從 classpath 的 `data/music_keywords.csv` 開啟 UTF-8 串流並檢查標頭和資料列。排名 HTTP 測試使用正式 `data/music_sites.csv` 驗證歌詞網站和串流平台標籤。封裝後以 `jar tf target/moogle-0.0.1-SNAPSHOT.jar` 確認 `BOOT-INF/classes/data/music_keywords.csv`、`BOOT-INF/classes/data/music_sites.csv`、`BOOT-INF/classes/application.properties` 和 `BOOT-INF/classes/static/index.html` 均存在。JAR 裡的 CSV 應與 repo 根目錄的來源檔一致。

## Mock 串接與完成條件

`fixtures/ranked-results.json` 是排序後的固定假資料（包含同名不同 URL 與同分情形），E 先以它驗證 UI；可從測試 resource 讀取或以 mock service 回傳，正式路由不可使用假資料替代上游。各模組用固定輸入，不以外部網站內容作精確分數測試。合併前在最新 main 執行 wrapper test 並附結果；全部通過後至少一次真人操作實際搜尋（須有合法 API key），檢查根/子頁分數、排序、空/錯誤狀態、兩次連續搜尋、手機版；記錄實測與限制。未通過不合併，不將文件當作實作完成證據。

## v1.1 真人驗收紀錄（2026-12-13）

- 驗收版本：`96b90ef`（PR #14 的實作提交）。本機以 Java 21 啟動，從 `/?ranked=1` 操作真實 Tavily 搜尋。
- 證據：使用者確認排名預覽成功回傳結果，並提供排名 API 的 JSON。候選內容為 Girls' Generation / SNSD，原始輸入字串未隨回應保存。爬取診斷以同一批 10 個公開網址、相同候選順序及共用 30 秒爬取期限重跑。

| 項目 | 狀態 | 實測結果 |
|---|---|---|
| 真實搜尋及結果排序 | 通過 | 回傳 10 筆候選。已評分的 2 筆依網站總分 146.25、6 排在前面，未評分的 8 筆依原始順位 1–7、10 排在最後。 |
| 網站與子頁分數 | 通過 | Kpop Profiles 根頁 133，子頁分數為 16、11、10，深度為 1、2、2，總分為 146.25。Urban Dictionary 根頁 22，深度 1 的子頁得 −32，總分為 6。 |
| 未評分降級 | 通過 | 8 筆保留原始候選，皆為 `scored=false`、兩項分數皆為 `null`、`subPages=[]`。另外 2 筆仍有評分。 |
| 部分爬取與標籤 | 部分驗證 | 所有候選均為 `partial=true`，因此皆無「內容完整」標籤。本次候選未命中網域清單，真人瀏覽器驗收尚未驗證網域標籤。 |
| 瀏覽器與其他 API 情境 | 後續補驗 | 結果見下方桌面瀏覽器與 API 補驗。 |

### 同一批候選的實站爬取診斷

| 候選 | 重跑觀察 |
|---|---|
| 兩個 Fandom 網址 | `robots.txt` 回 HTTP 403。爬蟲在取得根頁前停止。 |
| kpopping、Kiddle、Wikipedia | `robots.txt` 可讀，Moogle 的 robots 規則判定不允許對應候選路徑。 |
| Scribd | 根頁回 HTTP 200，但回應超過 1 MiB。相同檔案大小上限的 curl 診斷回報 exit 63。 |
| WordPress 候選 | DNS 未提供爬蟲可用的公開 IPv4。 |
| Definitions.net | 根頁回 HTTP 202、內容 0 bytes，未取得可評分的 HTML。 |
| Urban Dictionary、Kpop Profiles | 取得根頁及 1／3 個子頁。仍有站內連結因每節點子頁嘗試數或深度限制未走訪。 |

診斷重現了 2 筆可評分與 8 筆未評分。末筆開始時仍有約 19 秒，這次未觸發共用期限。以上實測只涵蓋該次候選與重跑時的網站回應。首頁切換待其餘驗收完成後評估。

### 補驗：桌面瀏覽器與 API

使用獨立的 Edge 無頭瀏覽器連線至本機排名預覽。在真實查詢後，以固定回應控制子頁數、完成順序、空結果與 HTTP 錯誤，避免把測試回應當成 Tavily 實際回應。

| 項目 | 方法 | 實測結果 |
|---|---|---|
| 畫面順序與未評分 | 真實 Tavily 查詢 `Girls' Generation`，逐筆比對畫面連結與排名回應 | 通過。10 張卡片順序和 API 一致，9 筆未評分卡片顯示「未評分」並隱藏分數。這是另一次查詢，候選可用性與上表不同。 |
| 歷史與相關建議詞 | 先查 `Girls' Generation 歌詞`，再查 `Girls' Generation` | 通過。畫面分開顯示 2 筆歷史和 5 筆相關詞，合計 7 筆；已成功查詢的詞出現在歷史，正規化後無重複。 |
| 無效查詢 | 呼叫本機 `/api/search/ranked?q=` | 通過。回 HTTP 400，代碼 `INVALID_QUERY`。 |
| 子頁展開 | 瀏覽器載入 5 筆子頁的 fixture | 通過。預設顯示前三筆，展開後依序顯示五筆。 |
| 連續查詢 | 瀏覽器以測試回應控制先發查詢較晚完成，另延後上一筆建議詞回應 | 通過。過時的排名結果及建議詞均未覆蓋最新查詢。 |
| 空結果與錯誤 | 瀏覽器模擬 HTTP 200 空陣列及 HTTP 502、503、504 | 通過。空結果顯示換詞提示和相關搜尋；三種錯誤均顯示重試提示。未在本次實測造訪相同的真實 Tavily 錯誤情境。 |
| 手機版 | 本輪暫緩 | 本次未驗證 320px／480px。 |

### 補驗：真實查詢評分覆蓋率

在本機既有服務以正式 Tavily 依序呼叫三次 `/api/search/ranked`。每種類型抽查一組，按 API 回傳的 `scored`、`partial` 與 `subPages` 統計。部分結果可以同時是已評分或未評分。

| 類型 | 查詢詞 | HTTP | 總筆數 | 已評分 | 未評分 | 部分結果 | 有子頁分數 |
|---|---|---|---|---|---|---|---|
| 歌手 | 周杰倫 | 200 | 9 | 2 | 7 | 9 | 2 |
| 歌曲 | Bohemian Rhapsody Queen | 200 | 9 | 2 | 7 | 9 | 1 |
| 專輯 | Abbey Road The Beatles 專輯 | 200 | 10 | 4 | 6 | 10 | 4 |
| 合計 | 三次查詢 | 皆為 200 | 28 | 8 | 20 | 28 | 7 |

本次樣本約 29% 可評分。三類查詢都能回傳結果，但每組未評分者皆多於已評分者。網站內容與候選會隨查詢及時間變動。HTTP 狀態與結果欄位無法判定各候選的失敗原因，後續可與 A 的爬蟲診斷對照。

### 補驗：A 爬蟲離線檢查（2026-12-15）

使用既有 `WebCrawler`，以固定抓取回應與測試時鐘執行六個案例。此檢查未發送網站或 Tavily 請求。表內的請求數是抓取替身被呼叫的次數。

| 案例 | 實測結果 |
|---|---|
| 自我連結與重複子頁 | 根頁依序連到自己、`/a`、`/a`、`/b`、`/c`。抓取替身只收到 `/robots.txt`、`/`、`/a`，結果只包含一個子頁且 `partial=true`。程式先扣子頁嘗試額度，再檢查連結是否已造訪。 |
| `robots.txt` 回 HTTP 403 | 只嘗試取得 robots 規則，未抓根頁。 |
| robots 規則禁止 | 只取得 robots 規則，未抓根頁。 |
| 根頁回 HTTP 202 | 取得 robots 規則後嘗試抓根頁，回傳 `root=null`、`partial=true`。 |
| 根頁回應超過 1 MiB | 取得 robots 規則後嘗試抓根頁，回傳 `root=null`、`partial=true`。 |
| 開始爬取時期限已耗盡 | 抓取替身未被呼叫，回傳 `root=null`、`partial=true`。 |

待 A 處理：先排除已造訪連結再扣除子頁額度，並補上回歸測試。現有結果只提供 `partial`，爬蟲也未留下可區分上述情境的停止紀錄，待 A 補上原因。
