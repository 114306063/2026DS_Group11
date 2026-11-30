# 測試與整合驗收

現有專案僅看到 Spring Boot contextLoads 測試；以下為必須新增的驗收案例，不代表已執行或已通過。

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
| A | 網頁超時/403/非 HTML/不安全 URL | 安全中止；partial 或根頁 fallback |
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
| E | 根頁失敗及子頁失敗 | fallback/partial；仍可排序其他結果 |
| E | 兩次不同查詢連續執行 | 資料互不污染 |
| E | UI 載入/錯誤/空結果、快慢請求 | 正確狀態；只有最新查詢可更新畫面 |
| E | 320px、480px、桌面；鍵盤 | 無水平溢出、可操作、保留 focus |
| E | 惡意 HTML 或 javascript URL | 不執行、不插入外部 HTML、不建立不安全連結 |

## Mock 串接與完成條件

`fixtures/ranked-results.json` 是排序後的固定假資料（包含同名不同 URL 與同分情形），E 先以它驗證 UI；可從測試 resource 讀取或以 mock service 回傳，正式路由不可使用假資料替代上游。各模組用固定輸入，不以外部網站內容作精確分數測試。合併前在最新 main 執行 wrapper test 並附結果；全部通過後至少一次真人操作實際搜尋（須有合法 API key），檢查根/子頁分數、排序、空/錯誤狀態、兩次連續搜尋、手機版；記錄實測與限制。未通過不合併，不將文件當作實作完成證據。
