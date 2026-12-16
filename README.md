# Moogle 音樂搜尋引擎

Moogle 是 2026DS Group 11 的資料結構專案，提供搜尋歌手、歌曲、專輯及音樂知識的入口。專案以 Java 17、Spring Boot 和 Maven 開發，前端使用原生 HTML、CSS 與 JavaScript。

## 目前功能

- 首頁 `/` 使用舊搜尋，呼叫 `GET /api/search?q=...`。可用 `/?ranked=1` 試用 v1.1 排名搜尋。
- `/?ranked=1&version=1.2` 使用新版排名。v1.2 整合查詢擴展、安全爬取、網站評分、摘要備援、網域標籤及相關搜尋。
- `GET /api/search/ranked?q=...&version=1.2` 回傳依共同尺度排序的結果。未帶版本的 ranked API 使用 v1.1。兩者皆可用於回歸比較。
- 真人搜尋的驗收結果、限制與首頁切換條件見 [v1.2 驗收報告](docs/V12_ACCEPTANCE.md)。

## 系統架構

瀏覽器經 Spring Boot 的 SearchController 呼叫搜尋 API。Ranker 整合 Tavily 候選、查詢關鍵字、網站樹、正式及備援評分，將排序結果交給首頁。完整模組責任見 [架構](docs/ARCHITECTURE.md)。

| 組員 | 既定分工 | 主要檔案 |
|---|---|---|
| A | 搜尋與爬蟲 | `TavilySearchService`、`WebCrawler` |
| B | 關鍵字資料庫 | `KeywordService`、`data/music_keywords.csv` |
| C | 單頁評分 | `PageRanker` |
| D | 網站評分 | `SiteRanker` |
| E | 系統整合 | 共用模型、`Ranker`、Controller、前端及整合測試 |

## 專案目錄

```text
.
├── .github/workflows/ci.yml
├── AGENTS.md
├── CONTRIBUTING.md
├── docs/
│   └── fixtures/ranked-results.json
├── data/music_keywords.csv
└── HW8_Group11/moogle/
    ├── pom.xml
    ├── mvnw
    ├── mvnw.cmd
    ├── .mvn/wrapper/
    └── src/
        ├── main/java/com/example/moogle/
        │   ├── controller/
        │   ├── model/
        │   └── service/
        ├── main/resources/
        │   ├── application.properties
        │   └── static/index.html
        └── test/java/com/example/moogle/
```

## 安裝與啟動

安裝 Git 與 Temurin JDK 17，將 `JAVA_HOME` 指向 JDK 並讓 `java` 可從終端機執行。Maven Wrapper 會使用專案指定的 Maven 版本（目前為 3.10.0），首次執行需要網路下載 Maven 和相依套件。

### Windows（PowerShell）

```powershell
git clone https://github.com/114306063/2026DS_Group11.git
cd 2026DS_Group11/HW8_Group11/moogle
java -version
.\mvnw.cmd -version
.\mvnw.cmd spring-boot:run
```

### macOS（zsh）

```zsh
git clone https://github.com/114306063/2026DS_Group11.git
cd 2026DS_Group11/HW8_Group11/moogle
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
java -version
sh mvnw -version
sh mvnw spring-boot:run
```

啟動後開啟 `http://localhost:8080/`。Tavily 預設停用，未設定金鑰也可以啟動。

### 啟用 Tavily 搜尋

在啟動前於同一個終端機設定 `TAVILY_API_KEY` 和 `TAVILY_ENABLED`，再執行對應平台的啟動指令。以下指令會以隱藏輸入讀取金鑰。

**Windows（PowerShell）**

```powershell
$env:TAVILY_API_KEY = [System.Net.NetworkCredential]::new('', (Read-Host 'Tavily API Key' -AsSecureString)).Password
$env:TAVILY_ENABLED = 'true'
.\mvnw.cmd spring-boot:run
```

**macOS（zsh）**

```zsh
read -rs 'TAVILY_API_KEY?Tavily API Key: '
printf '\n'
export TAVILY_API_KEY
export TAVILY_ENABLED=true
sh mvnw spring-boot:run
```

金鑰只放在本機環境變數中，切勿加入原始碼、文件或 Git。應用程式由執行環境讀取變數，`.env` 檔案不會自動載入。

## 測試

從 `HW8_Group11/moogle` 執行。測試可在未設定 Tavily 金鑰時執行。

```powershell
.\mvnw.cmd clean test
```

macOS 使用 `sh mvnw clean test`。GitHub Actions 會在 PR 以 `main` 為目標及 `main` 更新時，於 Ubuntu 使用 Temurin JDK 17 執行相同測試。CI 明確停用 Tavily。

## GitHub 協作

1. 確認工作樹狀態，從最新的 `main` 建立或同步自己的工作分支。
2. 在分工範圍內開發，執行 Maven Wrapper 測試，以 `git diff` 檢查變更，只暫存本次相關檔案。
3. 推送工作分支並開 PR 到 `main`，說明功能、變更檔案、介面影響、測試結果及已知問題。
4. 至少請一位組員審查，跨模組變更由相關負責人及 E 確認。測試通過後由 E 協調合併。

## 共同開發文件

- [AI 開發共同規範](AGENTS.md)
- [共同開發與 Git 協作規範](CONTRIBUTING.md)
- [系統架構](docs/ARCHITECTURE.md)
- [介面契約](docs/INTERFACE.md)
- [前端設計規範](docs/DESIGN_SYSTEM.md)
- [測試與整合驗收](docs/TESTING.md)
- [排名結果測試資料](docs/fixtures/ranked-results.json)
