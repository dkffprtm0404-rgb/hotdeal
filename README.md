<div align="center">

# 핫딜 레이더

### 커뮤니티 핫딜과 중고 매물을 한곳에서 비교하는 웹 애플리케이션

같은 상품의 판매처와 배송 조건을 비교하고, 과거 가격과 판매글 원문을 확인할 수 있습니다.

![Java](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.2.0-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![Thymeleaf](https://img.shields.io/badge/Thymeleaf-005F0F?style=flat-square&logo=thymeleaf&logoColor=white)
![JavaScript](https://img.shields.io/badge/Vanilla_JavaScript-F7DF1E?style=flat-square&logo=javascript&logoColor=black)

[주요 기능](#features) · [아키텍처](#architecture) · [설계 포인트](#design) · [로컬 실행](#getting-started) · [ngrok 공유](#sharing) · [상세 설정](#configuration) · [테스트 및 빌드](#verification)

</div>

## 프로젝트 소개

같은 제품도 커뮤니티마다 제목이 다르고 판매처별 배송비나 할인 조건이 다릅니다. 핫딜 레이더는 왓딜 RSS와 딜바고 RSS에서 확인한 게시글을 상품 단위로 정리해, 여러 게시판을 오가며 확인하던 정보를 한 화면에 보여줍니다. 관심 키워드를 등록해 새 글을 확인하거나, 중고 탭에서 같은 모델의 장터별 매물을 비교할 수 있습니다.

<a id="features"></a>
## 주요 기능

| 기능 | 구현 내용 |
| --- | --- |
| 커뮤니티 핫딜 | 펨코·아카라이브·퀘이사존·뽐뿌·루리웹·클리앙 글을 출처별로 필터링하고, 교차 게시된 상품을 한 카드에 표시 |
| 가격 이력 | 최근 1년 최저가, 최근 비교가, 확인된 과거가를 표시. 묶음 상품 단가와 외화의 원화 환산가도 제공 |
| 댓글·재고 확인 | 지원 게시글의 댓글 반응을 확인해 **반응 좋은 딜**을 표시하고, 11번가·롯데ON·컬리의 확인 가능한 재고 상태와 확인 시각을 제공 |
| 관심 상품 알림 | 로컬에서 등록한 키워드에 맞는 새 글과 토스 특가를 모아 보고, 탭을 열어 둔 동안 브라우저 알림 수신 |
| 토스 하루특가 | 진행 중 상품과 종료 시각, 날짜별 가격 이력 그래프를 표시. 설정 시 토스 쉐어링크로 구매 연결 |
| 중고 매물 비교 | 당근·번개장터·중고나라 매물의 등록가와 장터별 마지막 조회 시각을 표시. 최신순·낮은 가격순 정렬, 24시간 신규 등록·끌어올림·갱신 필터 지원 |

핫딜 목록은 품절·종료 글, 포인트 적립·응모 이벤트, 제목에서 식별된 생활잡화를 기본으로 숨깁니다. 화면에서 숨김 옵션을 바꿀 수 있고, 상품명과 출처 배지에서 게시글 원문으로 이동할 수 있습니다.

<a id="architecture"></a>
## 아키텍처

```mermaid
flowchart TB
    FEEDS["왓딜 · 딜바고 RSS"]
    EXTERNAL["토스 하루특가 · 중고 시세 · 연결된 피드"]

    subgraph SERVER["Spring Boot"]
        RADAR["핫딜 수집 · 상품 묶기 · 가격 비교"]
        MARKET["토스 특가 · 중고 매물 조회"]
        WEB["Spring MVC · Thymeleaf"]
    end

    DATA[("로컬 JSON · .data/")]
    LOCAL["로컬 웹 화면"]
    SHARED["ngrok 공개 화면"]

    FEEDS --> RADAR
    EXTERNAL --> MARKET
    RADAR <--> DATA
    MARKET <--> DATA
    RADAR --> WEB
    MARKET --> WEB
    WEB --> LOCAL
    WEB --> SHARED
```

| 구분 | 기술 | 용도 |
| --- | --- | --- |
| 언어·빌드 | Java 21, Maven Wrapper | 서버 실행, 테스트, JAR 빌드 |
| 서버 | Spring Boot 4.2.0, Spring MVC | 일정 기반 수집, 상품 비교, 웹 요청 처리 |
| 웹 화면 | Thymeleaf, CSS, Vanilla JavaScript | 핫딜과 중고 화면, 가격 이력, 브라우저 알림 |
| 저장 | 로컬 JSON, 브라우저 저장소 | 수집 결과·가격 기록·키워드는 서버에, 알림 기록과 팝업 설정은 브라우저에 저장 |

<a id="design"></a>
## 주요 설계 포인트

### 1. 상품 모델과 옵션을 기준으로 교차 게시 묶기

상품의 모델과 용량·색상·구성이 확인되면 커뮤니티나 판매처가 달라도 한 카드에 묶습니다. 예를 들어 하만카돈 LUNA와 LUNA 2, 보스 QC 울트라의 세대나 이어쿠션 구성은 구분합니다. 모델이 불명확한 경우에는 상품명·판매처·가격·배송 조건이 일치하고 게시 시간이 24시간 이내인 교차 게시를 묶습니다.

### 2. 배송비와 결제 조건을 반영한 가격 비교

모델과 구성이 같고 통화·일반 판매가·배송비를 확인할 수 있을 때 배송 포함 가격을 비교합니다. 카드 할인처럼 결제 조건이 붙은 가격은 같은 판매처와 같은 조건끼리 비교합니다. 최근 비교가는 30일 이내 이전 등록가를 기준으로 하며, 확인된 과거가는 왓딜 상세 또는 게시글 원문에서 확인한 경우 가격 이력에 반영합니다. 외화 환산가에는 ECB 기준 환율의 날짜가 표시됩니다. [왓딜](https://whatdeal.kr/) · [Frankfurter](https://frankfurter.dev/)

### 3. 출처와 조회 시점이 드러나는 중고 시세

상품 상세에서 확인한 최저 등록가, 장터별 매물, 판매글 원문을 볼 수 있습니다. 장터별로 마지막 조회 시각을 표시하며, 공개 표본에는 그 표본의 기준일을 표시합니다. 24시간 신규 등록과 끌어올림은 각각 최초 등록 시각과 끌어올림 시각이 확인된 매물에 적용됩니다. 갱신 시각만 확인되는 매물은 24시간 이내 갱신에서 볼 수 있습니다. 최근 판매가 기준은 자리요에 공개된 중고나라 판매완료 게시글의 등록가 중앙값입니다. 최근 7일 집계를 우선 사용하고, 해당 집계가 비어 있으면 30일 집계를 사용합니다. [자리요 공개 시세](https://zariyo.net/used/price/)

로컬 중고 탭의 **오늘 신규 매물 동향**은 수집 대상 모델 중 설정된 당근 지역에서 최초 등록 시각을 확인한 본체 매물을 집계합니다. 같은 게시글은 하루에 한 번 세고, 최근 4주 중 성공한 같은 요일 조회와 공통으로 확인한 시각까지의 건수를 비교합니다. 비교 기록이 쌓이기 전에는 오늘 확인한 건수를 표시합니다.

<a id="getting-started"></a>
## 로컬 실행

**필수 환경**은 JDK 21입니다. 저장소에 Maven Wrapper가 포함되어 있습니다.

```powershell
git clone https://github.com/dkffprtm0404-rgb/hotdeal.git
Set-Location hotdeal
java -version
.\mvnw.cmd spring-boot:run
```

실행 후 [핫딜 화면](http://127.0.0.1:4319/) 또는 [중고 탭](http://127.0.0.1:4319/used)을 엽니다. IntelliJ에서는 **Project SDK**를 Java 21로 지정하고 Maven 동기화 후 **Hotdeal - Spring Boot** 실행 구성을 선택합니다.

<a id="sharing"></a>
## ngrok로 화면 공유

ngrok CLI 설치와 계정 연결을 마친 뒤, 로컬 서버를 실행한 상태에서 별도 터미널에 아래 명령을 입력합니다. [ngrok CLI 시작 안내](https://ngrok.com/docs/gateway/endpoints/agent-cli-quickstart)

```powershell
ngrok http 127.0.0.1:4319
```

프로젝트의 `.data/ngrok.properties`에 ngrok가 표시한 HTTPS 주소의 **호스트명**을 넣고 Spring Boot를 다시 실행합니다. 예를 들어 주소가 `https://radar.example.test`이면 설정값은 아래와 같습니다.

```properties
hotdeal.public-host=radar.example.test
```

| 접속 방식 | 사용 범위 |
| --- | --- |
| 로컬 | 전체 조회 기능, 키워드·알림 설정, 수동 새로고침, 상태·댓글 확인, 설정된 Apify 수동 조회 |
| ngrok 공개 주소 | 핫딜·토스 하루특가·중고 조회와 원문 링크, 진행 중인 토스 특가의 가격 이력과 설정된 구매 링크 |

<a id="configuration"></a>
## 상세 설정

수집 결과, 가격 이력과 운영 설정 파일은 프로젝트의 `.data/`에 저장됩니다. 이 폴더는 [Git에서 제외됩니다](.gitignore).

<details>
<summary>핫딜 수집·추천 기준</summary>

- 왓딜 RSS를 3분마다 조회하고 딜바고 RSS에서 펨코 원문이 확인된 글을 보완합니다. 같은 펨코 글 번호가 두 피드에 있으면 한 번만 표시하고, 왓딜 조회에 실패하면 마지막 목록을 사용합니다. [왓딜 RSS](https://whatdeal.kr/rss.xml) · [딜바고 RSS](https://dealbago.com/feed.xml)
- 댓글 추천은 호평이 두 건 이상이고 주의 반응의 두 배를 넘으며, 확인한 댓글에 현재 품절 보고가 없는 글에 적용됩니다. 재고 확인 후 30분이 지나면 미확인으로 표시합니다.
- 확인된 과거가는 `.data/price-history.json`에 저장합니다. 같은 판매처·수량·등록가·배송비의 24시간 이내 재게시는 가격 비교에서 제외합니다.
- 토스 하루특가는 딜바고에서 15분마다 갱신합니다. 상세 평점 4.8점 이상과 리뷰 300개 이상을 충족한 상품은 **반응 좋은 딜**에 포함됩니다. [딜바고 토스 특가](https://dealbago.com/toss)

</details>

<details>
<summary>토스 쉐어링크 연결</summary>

토스 쉐어링크 관리자의 **연동 → API 키 발급**에서 서버의 공인 출발지 IP를 등록합니다. 발급받은 값과 회원 연동 ID를 `.data/toss-sharelink.properties`에 입력하고 서버를 다시 실행합니다. [토스 쉐어링크 인증 안내](https://sharelink-docs.toss.im/developers/open-api/auth)

```properties
hotdeal.toss.sharelink.access-key=
hotdeal.toss.sharelink.secret-key=
hotdeal.toss.sharelink.publisher-id=
```

상품명이나 구매 버튼을 누르면 확인된 토스 상품 옵션 번호로 쉐어링크를 발급합니다. 서버는 발급된 링크를 재사용합니다. [상품 쉐어링크 발급 API](https://sharelink-docs.toss.im/developers/open-api/api/link)

</details>

<details>
<summary>중고 데이터 연동과 조회 한도</summary>

초기 상품은 PS5 Pro, 닌텐도 스위치 2, 아이폰 15 프로, 갤럭시 Z 플립7, 소니 WH-1000XM6입니다. 플립7에는 판매글과 장터에서 확인한 S급·미개봉급 본체가 표시됩니다.

| 연동 | 설정 및 사용 범위 |
| --- | --- |
| 중고나라 최신순 | 로컬에서 PS5 Pro의 공개 매물을 3분마다 확인합니다. `HOTDEAL_USED_JOONGNA_LATEST=false`로 끌 수 있습니다. |
| 번개장터 공식 검색 | 발급받은 `HOTDEAL_USED_BUNJANG_ACCESS_KEY`와 `HOTDEAL_USED_BUNJANG_SECRET_KEY`를 설정합니다. 공식 조회에 성공하면 해당 결과를 사용합니다. |
| 외부 매물 피드 | 제공자가 공유를 허용한 HTTPS 주소를 `HOTDEAL_USED_FEED_URL`에 설정합니다. 인증이 필요하면 `HOTDEAL_USED_FEED_TOKEN`을 사용합니다. |
| Apify | `APIFY_TOKEN`을 설정하면 지원 모델의 매물을 약 24시간마다 조회하고, 로컬 플립7 상세에서 수동 갱신할 수 있습니다. `HOTDEAL_USED_APIFY_AUTO_REFRESH=false`로 자동 갱신을 끌 수 있습니다. |

Apify 자동 조회는 번개장터·중고나라 합계 $0.10, 플립7 수동 조회는 $0.05를 상한으로 설정합니다. 수동 조회 간격은 2분이며, 최근 7일 $1.20과 최근 31일 $5 한도를 수동·자동에 합산 적용합니다. Windows의 당근 조회는 Chrome 또는 Edge의 조회용 프로필을 사용합니다. 조회 지역은 `HOTDEAL_USED_APIFY_REGION_ID`와 `HOTDEAL_USED_APIFY_REGION_NAME`에 쉼표로 구분한 코드와 이름을 같은 순서로 설정합니다. [번개장터 API 발급 안내](https://api.bgzt.guide/) · [Apify 실행별 상한](https://docs.apify.com/api/v2/actor-run-sync-get-dataset-items-post)

</details>

<details>
<summary>중고 매물 피드 응답 예시</summary>

서버는 피드 URL에 `product`(상품 ID), `q`(검색어)를 붙여 GET으로 조회합니다. 매물 배열이 비어 있으면 해당 장터의 조회 결과가 0건입니다. 장터 키가 생략되거나 값이 `null`이면 자리요 공개 표본을 확인합니다. `postedAt`은 최초 등록 시각, `updatedAt`은 갱신 시각, `boostedAt`은 확인된 끌어올림 시각입니다. 각 시각은 확인된 경우에만 제공하면 됩니다.

```json
{
  "checkedAt": "2026-12-17T03:00:00Z",
  "markets": {
    "daangn": [],
    "bunjang": [],
    "joongna": [
      {
        "title": "PS5 Pro 풀박스",
        "price": 1200000,
        "currency": "KRW",
        "status": "SELLING",
        "url": "https://web.joongna.com/product/123456",
        "postedAt": "2026-12-15T11:00:00Z",
        "updatedAt": "2026-12-17T02:48:00Z",
        "condition": "개봉"
      }
    ]
  }
}
```

</details>

<details>
<summary>중고 상품 목록 설정 예시</summary>

`.data/used-products.json`에 상품 배열을 저장하고 서버를 다시 실행합니다. `aliases`는 모델의 다른 이름, `exclude`는 주변기기나 다른 에디션의 제외어입니다. `pricePage`에는 자리요 공개 시세 주소의 마지막 경로를, `photo`에는 [프로젝트에 포함된 사진](src/main/resources/static/used-media)의 파일명을 지정합니다.

```json
[
  {
    "id": "ps5-pro",
    "name": "소니 플레이스테이션 5 프로",
    "kind": "게임기",
    "query": "PS5 Pro",
    "aliases": ["플스5프로", "플레이스테이션5프로"],
    "exclude": ["프로야구", "거치대", "수직스탠드", "30주년"],
    "pricePage": "플스5-프로",
    "photo": "ps5-pro.jpg",
    "retailPrice": {
      "amount": 1298000,
      "label": "정가",
      "url": "https://blog.ko.playstation.com/2026/03/27/20260327-ps/"
    }
  }
]
```

</details>

<a id="verification"></a>
## 테스트 및 JAR 빌드

```powershell
.\mvnw.cmd test
```

[자동 테스트](src/test/java/com/example/hotdeal)는 RSS 파싱, 상품 묶기와 가격 이력, 토스 특가와 중고 피드, 로컬·공개 화면의 동작을 확인합니다.

```powershell
.\mvnw.cmd package
java -jar .\target\hotdeal-0.0.1-SNAPSHOT.jar
```
