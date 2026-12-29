import { defaultTracking, isMarkedEnded, isRewardEvent, normalizeKeyword, trackDeals } from './alerts.mjs';

const STORE_KEY = 'hotdeal-radar.tracking.v1';
const PAGE_SIZE = 40;
const SOURCE_LABELS = {
  fmkorea: '펨코', arca: '아카라이브', quasarzone: '퀘이사존',
  ppomppu: '뽐뿌', ruliweb: '루리웹', clien: '클리앙',
  toss: '딜바고 특가',
};
const CATEGORIES = {
  tech: /전자기기|노트북|태블릿|모니터|키보드|마우스|이어폰|헤드폰|스피커|그래픽\s*카드|라이젠|갤럭시|아이폰|충전기|보조\s*배터리|\b(?:ssd|cpu|gpu|ddr\d|rtx\s*\d+|ipad|macbook)\b/iu,
  game: /게임|닌텐도|스위치\s*2|플레이\s*스테이션|스팀|엑스박스|\b(?:steam|xbox|ps5|ps4)\b/iu,
  food: /과자|라면|커피|콜라|음료|주스|제로\s*탄산|쿠키|초콜릿|젤리|아이스\s*크림|우유|김치|만두|삼겹살|소고기|돼지고기|닭고기|한우|한돈|치킨|스테이크|햄버거|시리얼|스낵|맥주/iu,
  fashion: /패션|운동화|스니커즈|코트|패딩|재킷|자켓|바지|청바지|셔츠|후드|슬랙스|가방|양말|니트/iu,
  fragrance: /향수|오드\s*퍼퓸|오드\s*뚜왈렛|코롱|\b(?:parfum|edp|edt)\b/iu,
};
const HOUSEHOLD_ITEMS = [
  /물\s*티슈|(?:키친|페이퍼)\s*타[월올]|(?:각|미용)\s*티슈|화장지|휴지|종이\s*컵|(?:비닐|고무|위생)\s*장갑|(?:위생|지퍼)\s*백|(?:비닐|종량제|음식물\s*쓰레기)\s*봉투/u,
  /(?:세탁|주방|캡슐|액체|식기\s*세척기?)\s*세제|섬유\s*(?:유연제|탈취제)|세탁조\s*(?:클리너|세정제)|(?:욕실|변기|배수구|곰팡이|유리)\s*(?:클리너|세정제|제거제)|표백제|락스|손\s*세정제|수세미|행주|빨래\s*(?:망|집게)|청소\s*(?:포|솔)/u,
  /일회용\s*(?:접시|용기|도시락|빨대|숟가락|포크)|옷걸이|수납\s*바구니|(?:의류|책상|서랍)\s*정리함|(?:일회용|덴탈|방역)\s*마스크|마스크.{0,24}kf(?:94|80|ad)\b|kf(?:94|80|ad)\b.{0,24}마스크/iu,
];
const HOUSEHOLD_LABEL = /^(?:\[[^\]]+\]\s*)*\[?(?:생활잡화|생활용품|청소용품|주방소모품)(?:[\s\]:·/-]|$)/u;
const HOME_APPLIANCE = /청소기|식기\s*세척기|무선\s*물걸레|전동\s*칫솔|제습기|공기\s*청정기|가습기|건조기|세탁기|전기\s*(?:밥솥|포트|주전자|면도기)|전자\s*레인지|에어\s*프라이어|주방\s*가전|구강\s*세정기|헤어\s*드라이[어기]/u;
const HISTORY_LABELS = {
  LOWER: '최저가 갱신',
  NEAR: '최저가 근접',
  ABOVE: '평범',
};
const HISTORY_PERCENT = new Intl.NumberFormat('ko-KR', { maximumFractionDigits: 1 });
const PRICE_DIGITS = new Intl.NumberFormat('ko-KR');
const PRICE_CHART_PADDING = { top: 12, right: 16, bottom: 28, left: 64 };
const KST_TIME = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
});
const KST_DAY = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit',
});

const byId = id => document.getElementById(id);
const publicView = document.body.dataset.publicView === 'true';
const tossPriceDialog = byId('toss-price-trend')?.closest('dialog');
const tossAffiliateFeed = byId('toss-affiliate-feed');
const tossAffiliateAlerts = byId('toss-affiliate-alerts');
const refresh = byId('refresh');
const search = byId('search');
const filters = [...byId('filters').querySelectorAll('button')];
const categories = [...byId('category-filters').querySelectorAll('button')];
const dealViews = [...byId('deal-views').querySelectorAll('button')];
const hideEnded = byId('hide-ended');
const hideEvents = byId('hide-events');
const hideHousehold = byId('hide-household');
const feedList = byId('deals');
const emptyFeed = byId('empty-feed');
const emptyMessage = byId('empty-feed-message');
const emptyShowList = byId('empty-show-list');
const template = byId('deal-template');
const keywordInput = byId('new-keyword');
const keywordList = byId('keywords');
const keywordMessage = byId('keyword-message');
const desktopToggle = byId('desktop');
const desktopNote = byId('desktop-note');
const history = byId('history-list');
const toast = byId('toast');

let snapshot = { deals: [] };
let sourceFilter = 'all';
let categoryFilter = 'all';
let dealView = 'photos';
const failedPhotos = new Set();
let photoRedraw = 0;
let limit = PAGE_SIZE;
let busy = false;
let apiError = '';
let toastTimer;
let tracking = publicView ? defaultTracking() : loadTracking(defaultTracking());
let settingsRevision = -1;
let importingKeywords;
let tossPriceHistory;
let tossPriceRequest;
let tossPriceIndex = 0;

function make(tag, className, value) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (value !== undefined) node.textContent = value;
  return node;
}

function external(label, href, className) {
  const node = make('a', className, label);
  node.href = href;
  node.target = '_blank';
  node.rel = 'noopener noreferrer';
  return node;
}

function loadTracking(fallback) {
  try {
    const saved = JSON.parse(localStorage.getItem(STORE_KEY));
    if (Array.isArray(saved?.seen) && Array.isArray(saved.keywords) && Array.isArray(saved.history)) {
      return { ...defaultTracking(), ...saved };
    }
  } catch {
    // Keep this tab usable even if storage is disabled.
  }
  return fallback;
}

function updateTracking(update) {
  const apply = () => {
    const previous = loadTracking(tracking);
    tracking = update(previous);
    if (tracking !== previous) {
      try {
        localStorage.setItem(STORE_KEY, JSON.stringify(tracking));
      } catch {
        showToast('브라우저 알림 기록을 이 탭에만 보관합니다.');
      }
    }
    renderKeywords();
  };
  return navigator.locks ? navigator.locks.request(STORE_KEY, apply) : Promise.resolve(apply());
}

function showToast(text) {
  clearTimeout(toastTimer);
  toast.textContent = text;
  toast.hidden = false;
  toastTimer = setTimeout(() => { toast.hidden = true; }, 4500);
}

async function postLocal(path, input) {
  const response = await fetch(path, {
    method: 'POST',
    headers: input ? { 'Content-Type': 'application/json' } : undefined,
    body: input ? JSON.stringify(input) : undefined,
    signal: AbortSignal.timeout(13_000),
  });
  const data = await response.json();
  if (!response.ok) throw new Error(data.message ?? '설정을 저장하지 못했습니다.');
  return data;
}

function applyKeywordSettings(settings) {
  if (!settings || settings.revision <= settingsRevision) return Promise.resolve();
  return updateTracking(state => {
    if (settings.revision <= settingsRevision) return state;
    settingsRevision = settings.revision;
    return { ...state, keywords: settings.rules, springKeywords: true };
  }).then(renderFeed);
}

function importLegacyKeywords() {
  if (importingKeywords) return importingKeywords;
  const previous = loadTracking(tracking);
  if (previous.springKeywords || !previous.keywords.length) return Promise.resolve();
  importingKeywords = postLocal('/api/keywords', { action: 'import', rules: previous.keywords })
    .then(applyKeywordSettings).finally(() => { importingKeywords = undefined; });
  return importingKeywords;
}

async function saveKeyword(action, label) {
  await importLegacyKeywords();
  const settings = await postLocal('/api/keywords', { action, label });
  await applyKeywordSettings(settings);
}

function formatTime(value) {
  const date = new Date(value);
  const now = new Date();
  if (KST_DAY.format(date) === KST_DAY.format(now)) return KST_TIME.format(date);
  const [, month, day] = KST_DAY.format(date).split('-');
  return month + '.' + day + ' ' + KST_TIME.format(date);
}

function relativeTime(value) {
  const minutes = Math.floor((Date.now() - Date.parse(value)) / 60_000);
  if (minutes >= 0 && minutes < 2) return '방금';
  if (minutes >= 2 && minutes < 60) return minutes + '분 전';
  return formatTime(value);
}

function matchesFilter(deal, filter, watchedTerms) {
  if (filter === 'all') return true;
  if (filter === 'cross-posted') return new Set(deal.posts.map(post => post.source)).size > 1;
  if (filter === 'recommended') return deal.posts.some(isRecommendedPost);
  if (filter === 'watching') return deal.posts.some(post =>
    watchedTerms.some(term => normalizeKeyword(post.title).includes(term)));
  if (filter === 'arca-only') return deal.posts.every(post => post.source === 'arca');
  return deal.posts.some(post => post.source === filter);
}

function isConfirmedEnded(result) {
  return Boolean(confirmedEndLabel(result));
}

function confirmedEndLabel(result) {
  if (result?.stock === 'OUT_OF_STOCK') return '품절';
  if (result?.saleExpired) return '할인 마감';
  if (result?.increasedPrice) return '판매가 상승';
  if (result?.boardStatus === 'ENDED') return '종료 표시';
  return '';
}

function hasGoodReactions(post) {
  return reactionPriority(post) > 0;
}

function isRecommendedPost(post) {
  return post.source === 'toss' ? post.reviews?.recommended === true : hasGoodReactions(post);
}

function reactionPriority(post) {
  const result = snapshot.evidence?.[post.id];
  if (isMarkedEnded(post) || isConfirmedEnded(result)) return -1;
  if (result?.reactions?.recommended) return 1;
  return result?.reactions?.warning > 0 ? -1 : 0;
}

function isHouseholdGoods(post) {
  const title = post.title.normalize('NFKC').trim();
  if (HOUSEHOLD_ITEMS.some(pattern => pattern.test(title))) return true;
  return HOUSEHOLD_LABEL.test(title) && !HOME_APPLIANCE.test(title)
    && !Object.values(CATEGORIES).some(pattern => pattern.test(title));
}

function formatMoney(amount, currency = 'KRW') {
  return new Intl.NumberFormat('ko-KR', { style: 'currency', currency }).format(amount);
}

function describeEvidence(result) {
  const details = [];
  const basis = result.statusBasis === 'WHATDEAL' ? '왓딜' : '게시판';
  if (result.boardStatus === 'OPEN') details.push(basis + ' 진행 표시');
  if (result.boardStatus === 'ENDED') details.push(basis + ' 종료 확인');
  if (result.expiresAt) {
    details.push((result.saleExpired ? '할인 마감됨 ' : '할인 마감 ') + formatTime(result.expiresAt) + ' (한국 시간)');
  }
  if (result.increasedPrice) {
    details.push('쇼핑몰 판매가 ' + formatMoney(result.increasedPrice.amount, result.increasedPrice.currency) + '으로 상승');
  }
  if (result.stockMarket) {
    const labels = {
      IN_STOCK: '재고 있음 표시', OUT_OF_STOCK: '품절 표시',
      CHECK_OPTIONS: '옵션별 재고 확인 필요', UNKNOWN: '재고 미확인',
    };
    const checked = result.stockCheckedAt ? ' (' + formatTime(result.stockCheckedAt) + ' 확인)' : '';
    details.push(result.stockMarket + ' ' + (labels[result.stock] ?? labels.UNKNOWN) + checked);
  }
  if (!details.length) details.push('판매 상태 미확인');

  const reaction = result.reactions;
  if (reaction.sampled) {
    const counts = [
      reaction.goodPrice && '가격 호평 ' + reaction.goodPrice,
      reaction.bought && '구매 반응 ' + reaction.bought,
      reaction.goodTaste && '맛 호평 ' + reaction.goodTaste,
      reaction.warning && '주의 ' + reaction.warning,
    ].filter(Boolean);
    details.push('댓글 ' + reaction.sampled + '건' + (counts.length ? ' (' + counts.join(', ') + ')' : ''));
  }
  if (result.checkedAt && (result.statusBasis || reaction.sampled || !result.stockCheckedAt)) {
    details.push('게시글 확인 ' + formatTime(result.checkedAt));
  }
  return details.join(' · ');
}

function historyAmount(amount, currency, pack) {
  const money = formatMoney(amount, currency);
  if (!pack) return money;
  const precision = currency === 'KRW' || currency === 'JPY' ? 1 : 100;
  const rounded = Math.round(amount * precision) / precision;
  return pack.unit + '당 ' + (amount === rounded ? '' : '약 ') + money;
}

function historyReference(amount, currency, postedAt, market, pack) {
  const [year, month, day] = KST_DAY.format(new Date(postedAt)).split('-');
  const currentYear = KST_DAY.format(new Date()).slice(0, 4);
  const date = (year === currentYear ? '' : year + '/') + month + '/' + day;
  const bundle = pack?.count > 1 ? pack.count + pack.unit + ' ' + formatMoney(pack.total, currency) : '';
  const details = [date, market, bundle].filter(Boolean).join(' · ');
  return historyAmount(amount, currency, pack) + ' (' + details + ')';
}

function historyPercent(percent) {
  return percent === 0 ? '0.1% 미만' : HISTORY_PERCENT.format(Math.abs(percent)) + '%';
}

function priceChangeLabel(change, currency, pack, showPercent) {
  if (change.amount === 0) return '같은 가격';
  const amount = historyAmount(Math.abs(change.amount), currency, pack);
  const percent = showPercent && change.percent != null ? ' (' + historyPercent(change.percent) + ')' : '';
  return amount + percent + (change.amount < 0 ? ' 낮음' : ' 높음');
}

function renderPriceHistory(target, history) {
  const { currency, currentPack, lowestPack, changeFromLowest } = history;
  const recent = history.recent;
  const sameReference = recent && recent.postedAt === history.lowestAt
    && recent.market === history.lowestMarket && recent.amount === history.previousLow && recent.pack?.count === lowestPack?.count;
  const basis = history.shippingIncluded ? '배송 포함' : '상품가 기준';
  const reference = sameReference ? '1년 기록 최저·최근 비교가 ' : '1년 기록 최저 ';
  const lowest = historyReference(history.previousLow, currency, history.lowestAt, history.lowestMarket, lowestPack);
  target.textContent = reference + lowest + ' · ' + basis;
  target.title = '최근 1년 수집 기록 · 비교 가능한 가격이 있었던 ' + history.observedDays + '일'
    + (recent ? ' · 최근 비교가는 30일 이내 직전 등록가' : '');

  if (changeFromLowest) {
    const difference = priceChangeLabel(changeFromLowest, currency, currentPack, false);
    let movement = difference;
    if (changeFromLowest.percent) {
      const sign = changeFromLowest.amount < 0 ? '-' : '+';
      movement = sign + historyPercent(changeFromLowest.percent) + (sameReference ? ' (' + difference + ')' : '');
    }
    const current = '→ 지금' + (currentPack ? ' ' + historyAmount(history.currentAmount, currency, currentPack) : '');
    const details = [current, movement, HISTORY_LABELS[history.position]].filter(Boolean).join(' · ');
    target.append(make('span', 'deal-history-movement', details));
  }

  if (recent && !sameReference) {
    const reference = historyReference(recent.amount, currency, recent.postedAt, recent.market, recent.pack);
    const latest = '최근 비교가 ' + reference + ' · 현재 ' + priceChangeLabel(recent.change, currency, currentPack, true);
    target.append(make('span', 'deal-recent-price', latest));
  }
}

function renderDealInsights(row, post, recommendedPost) {
  const priceHint = snapshot.priceHints?.[post.id];
  const past = row.querySelector('.deal-history');
  if (priceHint?.history) {
    const history = priceHint.history;
    renderPriceHistory(past, history);
    past.dataset.position = history.position;
    past.hidden = false;
  } else if (post.price) {
    past.textContent = '1년 최저가 비교 기록 없음';
    past.hidden = false;
  }

  if (priceHint?.archived?.length) {
    const archive = row.querySelector('.deal-archive');
    const list = archive.querySelector('ul');
    for (const offer of priceHint.archived) {
      const item = document.createElement('li');
      const label = [KST_DAY.format(new Date(offer.postedAt)), formatMoney(offer.amount, offer.currency),
        offer.market, offer.payment].join(' · ');
      item.append(external(label, offer.url, 'history-link'));
      list.append(item);
    }
    archive.hidden = false;
  }

  const conversion = row.querySelector('.deal-conversion');
  if (priceHint?.estimatedWon != null) {
    conversion.textContent = '약 ' + formatMoney(priceHint.estimatedWon);
    conversion.title = '상품가 환산 · ECB 기준 환율 ' + priceHint.exchangeDate;
    conversion.hidden = false;
  }

  const status = row.querySelector('.deal-evidence');
  const showEvidence = (showUnchecked = false) => {
    const result = snapshot.evidence?.[post.id];
    const details = [];
    if (result && (showUnchecked || result.statusBasis || result.reactions.sampled || result.stockMarket
        || result.expiresAt || result.increasedPrice)) {
      details.push(describeEvidence(result));
    }
    if (recommendedPost && recommendedPost.id !== post.id && hasGoodReactions(recommendedPost)) {
      const reactions = snapshot.evidence[recommendedPost.id].reactions;
      details.push(SOURCE_LABELS[recommendedPost.source] + ' 댓글 호평 ' + reactions.positive + '건');
    }
    status.textContent = details.join(' · ');
    status.hidden = details.length === 0;
  };
  showEvidence();

  const button = row.querySelector('.deal-check');
  if (!button) return;
  button.setAttribute('aria-label', post.title + ' 상태와 댓글 확인');
  button.addEventListener('click', async () => {
    button.disabled = true;
    button.textContent = '확인 중';
    try {
      const response = await fetch('/api/deals/' + encodeURIComponent(post.id) + '/check', {
        method: 'POST',
        signal: AbortSignal.timeout(24_000),
      });
      if (response.status === 429) throw new Error('다른 글을 확인 중입니다. 잠시 후 다시 확인해 주세요.');
      if (!response.ok) throw new Error('글을 확인할 수 없습니다. 목록을 새로고침해 주세요.');
      const checked = await response.json();
      const previousPriority = reactionPriority(post);
      const previousImage = snapshot.evidence?.[post.id]?.imageUrl ?? null;
      snapshot.evidence = { ...snapshot.evidence, [post.id]: checked };
      if (hideEnded.checked && isConfirmedEnded(checked)) {
        showToast(describeEvidence(checked));
        renderFeed();
      } else if (reactionPriority(post) !== previousPriority || (checked.imageUrl ?? null) !== previousImage) {
        renderFeed();
      } else {
        showEvidence(true);
        updateFilterCounts();
      }
    } catch (failure) {
      showToast(failure.name === 'TimeoutError' ? '원문 확인에 시간이 걸렸습니다. 잠시 후 다시 시도해 주세요.' : failure.message);
    } finally {
      button.disabled = false;
      button.textContent = '상태·댓글 확인';
    }
  });
}

function shippingLabel(value) {
  if (!value) return '';
  const compact = value.replace(/\s+/gu, '');
  if (/^(?:무료|무배|무료배송|배송비무료|0원)$/u.test(compact)) return '무료배송';
  return /배송|택배|무배/u.test(value) ? value : '배송 ' + value;
}

function renderDealOffers(row, posts, lead) {
  const byMarket = new Map();
  for (const post of posts) {
    if (!post.market || post.market === '기타') continue;
    const hint = snapshot.priceHints?.[post.id];
    const market = normalizeKeyword(snapshot.evidence?.[post.id]?.stockMarket ?? hint?.total?.market ?? post.market)
      .replace(/^(?:coupang|쿠팡)(?:로켓(?:와우|배송|직구|프레시)?|와우)?$/u, '쿠팡')
      .replace(/^(?:g마켓|gmarket)$/u, '지마켓')
      .replace(/^롯데온$/u, '롯데on').replace(/^마켓컬리$/u, '컬리');
    const ended = isMarkedEnded(post) || isConfirmedEnded(snapshot.evidence?.[post.id]);
    if (!byMarket.has(market) || (byMarket.get(market).ended && !ended)) {
      byMarket.set(market, { post, hint, ended });
    }
  }
  if (byMarket.size < 2) return;

  const offers = [...byMarket.values()];
  if (offers.every(({ hint }) => hint?.total?.standard && hint.total.currency === offers[0].hint?.total?.currency)) {
    offers.sort((a, b) => Number(a.ended) - Number(b.ended) || a.hint.total.amount - b.hint.total.amount);
  }
  const section = row.querySelector('.deal-offers');
  const list = section.querySelector('ul');
  for (const { post, hint, ended } of offers) {
    const entry = document.createElement('li');
    const market = document.createElement('strong');
    market.textContent = post.market;
    const delivery = hint?.total
      ? '배송 포함 ' + formatMoney(hint.total.amount, hint.total.currency)
      : (shippingLabel(post.shipping) || '배송비 미확인');
    const terms = hint?.total && !hint.total.standard ? ' · 할인 조건 확인' : '';
    const result = snapshot.evidence?.[post.id];
    const status = ended ? ' · ' + (confirmedEndLabel(result) || '종료 표시')
      : result?.stock === 'CHECK_OPTIONS' ? ' · 옵션별 재고' : '';
    entry.append(market, ' ' + (post.price ?? '가격 미표기') + ' · ' + delivery + terms + status);
    if (post.id !== lead.id && hint?.history) {
      const history = document.createElement('span');
      renderPriceHistory(history, hint.history);
      entry.append(history);
    }
    list.append(entry);
  }
  section.hidden = false;
}

function displayedPost(deal) {
  const preferred = sourceFilter === 'recommended' ? deal.posts.find(isRecommendedPost)
    : deal.posts.find(item => item.source === sourceFilter);
  return preferred ?? deal.posts[0];
}

function tossProductId(post) {
  return post.source === 'toss' ? /^toss:(\d{1,16}):\d+$/u.exec(post.id)?.[1] : undefined;
}

function dealDestination(post) {
  const productId = tossProductId(post);
  return productId ? '/api/toss/' + productId + '/purchase' : post.url;
}

function tossPriceText(price) {
  return PRICE_DIGITS.format(price) + '원';
}

function shortPriceDate(date) {
  return Number(date.slice(5, 7)) + '/' + Number(date.slice(8, 10));
}

function tossPricePositions(width, points) {
  const { left, right } = PRICE_CHART_PADDING;
  const plotWidth = width - left - right;
  const first = Date.parse(points[0].date);
  const last = Date.parse(points.at(-1).date);
  return points.map(record => last === first ? left + plotWidth / 2
    : left + (Date.parse(record.date) - first) / (last - first) * plotWidth);
}

function tossPriceScale(low, high) {
  const target = Math.max(1, (high - low) / 3, high * .015);
  const base = 10 ** Math.floor(Math.log10(target));
  const step = [1, 2, 2.5, 5, 10].find(factor => factor * base >= target) * base;
  const lower = Math.max(0, Math.floor(low / step) * step);
  const upper = Math.max(lower + step, Math.ceil(high / step) * step);
  return { lower, upper, step };
}

function selectTossPrice(index) {
  const points = tossPriceHistory?.chart;
  if (!points?.length) return;
  const next = Math.max(0, Math.min(index, points.length - 1));
  if (next === tossPriceIndex) return;
  tossPriceIndex = next;
  drawTossPriceChart();
}

function selectTossPriceAt(offset) {
  const points = tossPriceHistory?.chart;
  if (!points || points.length < 2) return;
  const positions = tossPricePositions(byId('toss-price-chart').clientWidth, points);
  const nearest = positions.reduce((index, position, candidate) =>
    Math.abs(position - offset) < Math.abs(positions[index] - offset) ? candidate : index, 0);
  selectTossPrice(nearest);
}

function drawTossPriceChart() {
  const points = tossPriceHistory?.chart;
  if (!tossPriceDialog?.open || !points?.length) return;
  const selected = tossPriceIndex;
  const chosen = points[selected];
  const date = byId('toss-price-selected-date');
  date.dateTime = chosen.date;
  date.textContent = shortPriceDate(chosen.date);
  byId('toss-price-selected').textContent = tossPriceText(chosen.price);
  byId('toss-price-previous').disabled = selected === 0;
  byId('toss-price-next').disabled = selected === points.length - 1;
  for (const row of byId('toss-price-rows').rows) {
    if (row.dataset.date === chosen.date) row.setAttribute('aria-current', 'date');
    else row.removeAttribute('aria-current');
  }

  const chart = byId('toss-price-chart');
  chart.setAttribute('aria-valuenow', String(selected + 1));
  chart.setAttribute('aria-valuetext', chosen.date + ' ' + tossPriceText(chosen.price));
  const context = chart.getContext('2d');
  const { clientWidth: width, clientHeight: height } = chart;
  const { top, right, bottom, left } = PRICE_CHART_PADDING;
  if (!context || width <= left + right || height <= top + bottom) return;
  const scale = Math.min(window.devicePixelRatio || 1, 2);
  chart.width = Math.round(width * scale);
  chart.height = Math.round(height * scale);
  context.scale(scale, scale);

  const style = getComputedStyle(chart);
  const accent = style.getPropertyValue('--green').trim();
  const prices = points.map(record => record.price);
  const { lower, upper, step } = tossPriceScale(Math.min(...prices), Math.max(...prices));
  const y = price => top + (upper - price) / (upper - lower) * (height - top - bottom);
  const positions = tossPricePositions(width, points);

  context.font = '12px ' + style.fontFamily;
  context.fillStyle = style.getPropertyValue('--muted').trim();
  context.strokeStyle = style.getPropertyValue('--line').trim();
  context.textAlign = 'right';
  context.textBaseline = 'middle';
  for (let tick = lower; tick <= upper; tick += step) {
    const line = y(tick);
    context.fillText(PRICE_DIGITS.format(Math.round(tick)), left - 8, line);
    context.beginPath();
    context.moveTo(left, line);
    context.lineTo(width - right, line);
    context.stroke();
  }
  const labelCount = Math.min(points.length, width < 420 ? 3 : 5);
  for (let index = 0; index < labelCount; index++) {
    const point = Math.round(index * (points.length - 1) / Math.max(1, labelCount - 1));
    context.textAlign = labelCount === 1 ? 'center' : index === 0 ? 'left' : index === labelCount - 1 ? 'right' : 'center';
    context.fillText(shortPriceDate(points[point].date), positions[point], height - 10);
  }

  const trend = new Path2D();
  trend.moveTo(positions[0], y(prices[0]));
  for (let index = 1; index < prices.length; index++) trend.lineTo(positions[index], y(prices[index]));
  if (points.length > 1) {
    const area = new Path2D(trend);
    area.lineTo(positions.at(-1), height - bottom);
    area.lineTo(positions[0], height - bottom);
    area.closePath();
    context.fillStyle = style.getPropertyValue('--accent').trim();
    context.fill(area);
  }

  context.save();
  context.strokeStyle = accent;
  context.globalAlpha = .4;
  context.setLineDash([4, 4]);
  context.beginPath();
  context.moveTo(positions[selected], top);
  context.lineTo(positions[selected], height - bottom);
  context.stroke();
  context.restore();

  context.strokeStyle = accent;
  context.lineWidth = 2;
  context.lineJoin = 'round';
  context.stroke(trend);
  context.beginPath();
  context.arc(positions[selected], y(chosen.price), 6, 0, Math.PI * 2);
  context.fillStyle = style.getPropertyValue('--surface').trim();
  context.fill();
  context.beginPath();
  context.arc(positions[selected], y(chosen.price), 4, 0, Math.PI * 2);
  context.fillStyle = accent;
  context.fill();
}

function renderTossPriceHistory({ records, chart }) {
  const latest = records.at(-1);
  const previous = records.at(-2);
  const prices = chart.map(record => record.price);
  byId('toss-price-latest').textContent = tossPriceText(latest.price);
  byId('toss-price-low').textContent = tossPriceText(Math.min(...prices));
  byId('toss-price-high').textContent = tossPriceText(Math.max(...prices));
  byId('toss-price-count').textContent = PRICE_DIGITS.format(records.length) + '건';

  const movement = byId('toss-price-change');
  movement.hidden = !previous;
  if (previous) {
    const difference = latest.price - previous.price;
    const direction = difference < 0 ? '하락' : '상승';
    const percent = previous.price ? ' (' + HISTORY_PERCENT.format(Math.abs(difference) / previous.price * 100) + '%)' : '';
    movement.dataset.direction = difference < 0 ? 'down' : 'other';
    movement.textContent = difference
      ? '직전 ' + tossPriceText(previous.price) + ' 대비 ' + tossPriceText(Math.abs(difference)) + ' ' + direction + percent
      : '직전 기록과 같은 가격';
  }
  byId('toss-price-rows').replaceChildren(...[...records].reverse().map(record => {
    const row = make('tr');
    row.dataset.date = record.date;
    row.append(make('td', '', record.date), make('td', '', tossPriceText(record.price)));
    return row;
  }));

  const first = chart[0].date;
  const last = chart.at(-1).date;
  byId('toss-price-period').textContent = first === last ? last.replaceAll('-', '.')
    : first.slice(0, 4) === last.slice(0, 4) ? shortPriceDate(first) + ' – ' + shortPriceDate(last)
    : first.replaceAll('-', '.') + ' – ' + last.replaceAll('-', '.');
  const canvas = byId('toss-price-chart');
  canvas.setAttribute('aria-valuemax', String(chart.length));
  canvas.tabIndex = chart.length > 1 ? 0 : -1;
  tossPriceIndex = chart.length - 1;
  byId('toss-price-status').hidden = true;
  byId('toss-price-data').hidden = false;
  drawTossPriceChart();
}

async function showTossPriceHistory(post, productId) {
  tossPriceRequest?.abort();
  const request = new AbortController();
  tossPriceRequest = request;
  tossPriceHistory = undefined;
  const status = byId('toss-price-status');
  status.textContent = '가격 기록을 확인하는 중입니다.';
  status.hidden = false;
  byId('toss-price-data').hidden = true;
  byId('toss-price-product').textContent = post.title;
  byId('toss-price-source').href = post.url;
  byId('toss-price-buy').href = dealDestination(post);
  byId('toss-price-records').open = false;
  if (!tossPriceDialog.open) tossPriceDialog.showModal();
  tossPriceDialog.querySelector('.toss-price-body').scrollTop = 0;

  try {
    const response = await fetch('/api/toss/' + productId + '/history', {
      signal: AbortSignal.any([request.signal, AbortSignal.timeout(8_000)]),
    });
    if (!response.ok) throw new Error();
    const history = await response.json();
    if (request.signal.aborted || !tossPriceDialog.open) return;
    if (!history.records.length) {
      status.textContent = '공개된 가격 기록이 없습니다.';
      return;
    }
    tossPriceHistory = history;
    renderTossPriceHistory(history);
  } catch {
    if (!request.signal.aborted) {
      status.textContent = '가격 기록을 불러오지 못했습니다. 잠시 뒤 다시 열어 주세요.';
    }
  }
}

function dealImages(deal, post = displayedPost(deal)) {
  return [...new Set([post, ...deal.posts].map(item => snapshot.evidence?.[item.id]?.imageUrl)
    .filter(url => url && !failedPhotos.has(url)))];
}

function dealRow(deal, openDetails) {
  const row = template.content.firstElementChild.cloneNode(true);
  row.dataset.dealId = deal.id;
  const post = displayedPost(deal);
  const title = row.querySelector('.deal-title');
  title.textContent = post.title;
  title.href = dealDestination(post);

  const sources = row.querySelector('.deal-sources');
  for (const item of deal.posts) {
    const badge = external(SOURCE_LABELS[item.source], item.url, 'source ' + item.source);
    badge.setAttribute('aria-label', SOURCE_LABELS[item.source] + ' 원문 ' + item.title);
    sources.append(badge);
  }
  const market = row.querySelector('.deal-market');
  market.textContent = post.market;
  market.hidden = !post.market;

  const price = row.querySelector('.deal-price');
  price.firstElementChild.textContent = post.price ?? '가격 미표기';
  price.classList.toggle('unknown', !post.price);
  const shipping = price.querySelector('.deal-shipping');
  shipping.textContent = shippingLabel(post.shipping);
  shipping.hidden = !post.shipping;

  const time = row.querySelector('time');
  time.dateTime = post.postedAt;
  time.title = formatTime(post.postedAt) + ' (한국 시간)';
  time.textContent = relativeTime(post.postedAt);
  renderDealOffers(row, deal.posts, post);
  if (post.source === 'toss') {
    row.querySelector('.deal-check')?.remove();
    const deadline = row.querySelector('.deal-evidence');
    const summary = ['하루특가 종료 ' + formatTime(post.endsAt)];
    if (post.reviews?.rating != null) summary.push('평점 ' + post.reviews.rating);
    if (post.reviews) summary.push('리뷰 ' + PRICE_DIGITS.format(post.reviews.count) + '개');
    deadline.textContent = summary.join(' · ');
    deadline.hidden = false;
    const productId = tossProductId(post);
    if (tossPriceDialog && productId) {
      const button = make('button', 'deal-check toss-price-open', '가격 이력');
      button.type = 'button';
      button.setAttribute('aria-haspopup', 'dialog');
      button.addEventListener('click', () => { void showTossPriceHistory(post, productId); });
      row.querySelector('.deal-insights').append(button);
    }
  } else {
    renderDealInsights(row, post, deal.posts.find(hasGoodReactions));
  }
  const details = row.querySelector('.deal-details');
  details.hidden = !details.querySelector('.deal-check, .deal-offers:not([hidden]), .deal-archive:not([hidden]),'
    + ' .deal-history:not([hidden]), .deal-evidence:not([hidden])');
  details.open = dealView === 'list' || openDetails.has(deal.id);

  const images = dealImages(deal, post);
  if (images.length) {
    const photo = row.querySelector('.deal-photo');
    const thumbnail = photo.querySelector('img');
    photo.href = title.href;
    const loadNext = () => {
      const url = images.shift();
      photo.hidden = !url;
      row.classList.toggle('has-photo', Boolean(url));
      if (url) thumbnail.src = url;
    };
    thumbnail.addEventListener('error', () => {
      failedPhotos.add(thumbnail.getAttribute('src'));
      loadNext();
      if (dealView === 'photos' && photo.hidden && row.isConnected) {
        row.hidden = true;
        if (!photoRedraw) {
          photoRedraw = requestAnimationFrame(() => {
            photoRedraw = 0;
            renderFeed();
          });
        }
      }
    });
    loadNext();
  }
  return row;
}

function tossGroups() {
  return (snapshot.tossDeals?.deals ?? []).map(deal => ({
    id: deal.id,
    posts: [{ ...deal, source: 'toss', market: '토스쇼핑', shipping: '', postedAt: deal.detectedAt }],
  }));
}

function matchingDeals() {
  const needle = normalizeKeyword(search.value);
  const preference = CATEGORIES[categoryFilter];
  const visible = [...(snapshot.browseDeals ?? snapshot.deals), ...tossGroups()].map(deal => ({
    ...deal,
    posts: deal.posts.filter(post => (!hideEnded.checked || !isMarkedEnded(post))
      && (!hideEnded.checked || !isConfirmedEnded(snapshot.evidence?.[post.id]))
      && (!hideEvents.checked || !isRewardEvent(post))
      && (!hideHousehold.checked || !isHouseholdGoods(post))),
  })).filter(deal => deal.posts.length);
  return visible.filter(deal => (!needle || deal.posts.some(post =>
    normalizeKeyword(post.title + ' ' + post.market).includes(needle)))
    && (!preference || deal.posts.some(post => preference.test(post.title))));
}

function dealsInView(matching) {
  return dealView === 'photos' ? matching.filter(deal => dealImages(deal).length) : matching;
}

function updateFilterCounts(matching = dealsInView(matchingDeals()),
  watchedTerms = tracking.keywords.map(rule => normalizeKeyword(rule.label)).filter(Boolean)) {
  for (const button of filters) {
    button.setAttribute('aria-pressed', String(sourceFilter === button.dataset.filter));
    const count = matching.filter(deal => matchesFilter(deal, button.dataset.filter, watchedTerms)).length;
    button.querySelector('.count').textContent = String(count);
  }
  const selected = filters.find(button => button.dataset.filter === sourceFilter);
  const sourceLabel = byId('active-feed-source');
  sourceLabel.textContent = selected?.firstChild.textContent.trim() ?? '';
  sourceLabel.hidden = sourceFilter === 'all';
}

function mixSources(ordered) {
  const community = [];
  const toss = [];
  for (const deal of ordered) {
    const group = displayedPost(deal).source === 'toss' ? toss : community;
    group.push(deal);
  }

  const mixed = [];
  const pairs = Math.min(community.length, toss.length);
  for (let index = 0; index < pairs; index += 1) {
    mixed.push(community[index], toss[index]);
  }
  return mixed.concat(community.slice(pairs), toss.slice(pairs));
}

function renderFeed() {
  const needle = normalizeKeyword(search.value);
  const watchedTerms = tracking.keywords.map(rule => normalizeKeyword(rule.label)).filter(Boolean);
  const matching = matchingDeals();
  const inView = dealsInView(matching);
  const ordered = inView.filter(deal => matchesFilter(deal, sourceFilter, watchedTerms))
    .sort((left, right) => Date.parse(displayedPost(right).postedAt) - Date.parse(displayedPost(left).postedAt));
  const filtered = sourceFilter === 'recommended' || sourceFilter === 'all' ? mixSources(ordered) : ordered;
  const noPhotos = dealView === 'photos' && filtered.length === 0
    && matching.some(deal => matchesFilter(deal, sourceFilter, watchedTerms));
  updateFilterCounts(inView, watchedTerms);

  const openDetails = new Set(dealView === 'photos' && feedList.dataset.view === 'photos'
    ? Array.from(feedList.querySelectorAll('.deal-details[open]'), details => details.closest('.deal').dataset.dealId)
    : []);
  feedList.dataset.view = dealView;
  for (const button of dealViews) button.setAttribute('aria-pressed', String(button.dataset.dealView === dealView));

  const description = (dealView === 'photos' ? '사진이 있는 핫딜 ' : '핫딜 ') + filtered.length + '건';
  const results = byId('results-count');
  if (results.textContent !== description) results.textContent = description;
  const shown = filtered.slice(0, limit);
  if (tossAffiliateFeed) tossAffiliateFeed.hidden = !shown.some(deal => displayedPost(deal).source === 'toss');
  feedList.hidden = filtered.length === 0;
  emptyFeed.hidden = filtered.length > 0;
  emptyShowList.hidden = !noPhotos;
  feedList.replaceChildren(...shown.map(deal => dealRow(deal, openDetails)));
  if (!filtered.length) {
    if (noPhotos) {
      emptyMessage.textContent = '이 조건에서 사진을 확인한 핫딜이 없어요.';
    } else if (sourceFilter === 'toss' && snapshot.tossDeals?.unavailable && !snapshot.tossDeals.deals.length) {
      emptyMessage.textContent = '딜바고 하루특가를 불러오지 못했습니다.';
    } else if (sourceFilter === 'toss' && !snapshot.tossDeals?.checkedAt && !apiError) {
      emptyMessage.textContent = '딜바고 하루특가를 확인하는 중입니다.';
    } else if (needle) {
      emptyMessage.textContent = '검색 조건에 맞는 핫딜이 없습니다.';
    } else if (sourceFilter === 'watching' && !watchedTerms.length) {
      emptyMessage.textContent = '알림 키워드를 등록하면 여기에 해당 핫딜이 표시됩니다.';
    } else if (sourceFilter === 'recommended' && snapshot.checkedAt) {
      emptyMessage.textContent = '현재 추천 기준을 충족한 핫딜이 없습니다.';
    } else if (!snapshot.checkedAt && !snapshot.error && !apiError) {
      emptyMessage.textContent = '첫 목록을 불러오는 중입니다.';
    } else if (!snapshot.checkedAt) {
      emptyMessage.textContent = '핫딜을 불러오지 못했습니다. 잠시 후 새로고침해 주세요.';
    } else {
      emptyMessage.textContent = '이 필터에 해당하는 핫딜이 없습니다.';
    }
  }
  byId('more').hidden = filtered.length <= limit;
}

function selectDealView(view) {
  if (dealView === view) return;
  dealView = view;
  limit = PAGE_SIZE;
  renderFeed();
}

function renderStatus(manual = false) {
  const warning = byId('connection-warning');
  const message = apiError || snapshot.error || snapshot.cacheError;
  warning.textContent = message ? message + (snapshot.checkedAt && (apiError || snapshot.error)
    ? ' 마지막으로 받은 목록을 표시합니다.' : '') : '';
  warning.hidden = !message;

  const status = byId('sync-status');
  const statusLabel = byId('sync-label');
  if (message) {
    status.dataset.state = 'warning';
    statusLabel.textContent = snapshot.checkedAt ? '마지막 갱신 ' + formatTime(snapshot.checkedAt) : '연결 확인 필요';
  } else if (snapshot.checkedAt) {
    status.dataset.state = 'ready';
    statusLabel.textContent = '최근 갱신 ' + formatTime(snapshot.checkedAt);
  } else {
    status.dataset.state = 'waiting';
    statusLabel.textContent = '첫 목록 확인 중';
  }
  if (refresh) {
    const checking = manual || snapshot.checking;
    refresh.disabled = Boolean(checking);
    byId('refresh-label').textContent = checking ? '확인 중' : '새로고침';
  }
}

function renderKeywords() {
  keywordList.hidden = !tracking.keywords.length;
  keywordList.replaceChildren(...tracking.keywords.map(rule => {
    const chip = make('li', 'keyword', rule.label);
    const remove = make('button', 'remove-keyword', '×');
    remove.type = 'button';
    remove.setAttribute('aria-label', rule.label + ' 삭제');
    remove.addEventListener('click', async () => {
      try {
        await saveKeyword('remove', rule.label);
        keywordInput.focus();
      } catch (error) {
        showToast(error.message);
      }
    });
    chip.append(remove);
    return chip;
  }));

  const supported = 'Notification' in window;
  const permitted = supported && Notification.permission === 'granted';
  desktopToggle.disabled = !supported;
  desktopToggle.setAttribute('aria-checked', String(permitted && tracking.desktop));
  if (!supported) {
    desktopNote.textContent = '현재 브라우저에서는 아래 최근 알림을 확인해 주세요.';
  } else if (Notification.permission === 'denied') {
    desktopNote.textContent = '브라우저의 사이트 권한에서 알림을 허용해 주세요.';
  } else {
    desktopNote.textContent = '탭을 열어 둔 동안 데스크톱 알림을 받을 수 있습니다.';
  }

  const unread = byId('unread');
  unread.textContent = String(tracking.unread);
  unread.hidden = !tracking.unread;
  byId('mark-read').hidden = !tracking.unread;
  byId('empty-history').hidden = Boolean(tracking.history.length);
  if (tossAffiliateAlerts) tossAffiliateAlerts.hidden = !tracking.history.some(alert => alert.post.source === 'toss');
  history.hidden = !tracking.history.length;
  history.replaceChildren(...tracking.history.map(alert => {
    const item = make('li', 'history-item');
    const meta = make('span', 'history-meta', alert.keywords.join(', ') + ' · ' + SOURCE_LABELS[alert.post.source]);
    const label = external(alert.post.title, dealDestination(alert.post), 'history-link');
    item.append(meta, label);
    return item;
  }));
}

async function checkAlerts() {
  const checkedAt = snapshot.checkedAt;
  const tossCheckedAt = snapshot.tossDeals?.checkedAt;
  if (!(checkedAt || tossCheckedAt)
      || (checkedAt === tracking.checkedAt && tossCheckedAt === tracking.tossCheckedAt)) return;
  const groups = [...snapshot.deals, ...tossGroups()];
  let fresh = [];
  await updateTracking(previous => {
    if (checkedAt === previous.checkedAt && tossCheckedAt === previous.tossCheckedAt) return previous;
    const result = trackDeals(previous, groups);
    fresh = result.fresh;
    return { ...result.tracking, checkedAt, tossCheckedAt };
  });

  if (!fresh.length) return;
  const label = '새 키워드 알림 ' + fresh.length + '건';
  showToast(label);
  if (tracking.desktop && 'Notification' in window && Notification.permission === 'granted') {
    try {
      const notification = new Notification(label, {
        body: fresh.slice(0, 2).map(alert => alert.post.title).join('\n'),
        tag: 'hotdeal-radar',
      });
      notification.onclick = () => {
        window.focus();
        byId('history-title').scrollIntoView({ behavior: 'smooth', block: 'nearest' });
        notification.close();
      };
    } catch {
      // The same match is available in the on-page history.
    }
  }
}

async function loadFeed(manual = false) {
  if (busy || (manual && publicView)) return;
  busy = true;
  if (manual) renderStatus(true);
  const previous = snapshot.checkedAt;
  const previousError = apiError || snapshot.error;
  const previousInsights = JSON.stringify([snapshot.evidence, snapshot.priceHints]);
  const previousTossDeals = JSON.stringify(snapshot.tossDeals);
  try {
    const response = await fetch(manual ? '/api/refresh' : '/api/deals', {
      method: manual ? 'POST' : 'GET',
      signal: AbortSignal.timeout(manual ? 75_000 : 8_000),
    });
    if (!response.ok) throw new Error('HTTP ' + response.status);
    snapshot = await response.json();
    apiError = '';
  } catch {
    apiError = publicView ? '핫딜 목록에 연결할 수 없습니다. 잠시 후 다시 확인해 주세요.'
      : '로컬 서버에 연결할 수 없습니다. 실행 창을 확인해 주세요.';
    // Do not leave the refresh button disabled if a previous request had been running.
    snapshot.checking = false;
  } finally {
    busy = false;
    renderStatus();
    if (previous !== snapshot.checkedAt || previousError !== (apiError || snapshot.error)
        || previousTossDeals !== JSON.stringify(snapshot.tossDeals)
        || previousInsights !== JSON.stringify([snapshot.evidence, snapshot.priceHints])) {
      renderFeed();
    } else {
      for (const time of feedList.querySelectorAll('time')) time.textContent = relativeTime(time.dateTime);
    }
  }

  if (manual && !apiError && !snapshot.error) {
    if (previous !== snapshot.checkedAt) showToast('최신 목록을 확인했습니다.');
    else if (snapshot.nextManualAt) showToast('다음 수동 확인은 ' + KST_TIME.format(new Date(snapshot.nextManualAt)) + ' 이후 할 수 있습니다.');
  }
  if (!apiError && !publicView) {
    try {
      await importLegacyKeywords();
      await applyKeywordSettings(snapshot.keywords);
    } catch (error) {
      keywordMessage.textContent = error.message;
      keywordMessage.hidden = false;
    }
    await checkAlerts();
  }
}

if (!publicView) {
  byId('keyword-form').addEventListener('submit', async event => {
    event.preventDefault();
    const label = keywordInput.value.trim();
    const needle = normalizeKeyword(label);
    if (!needle) return;
    try {
      await saveKeyword('add', label);
      keywordMessage.hidden = true;
      keywordInput.value = '';
    } catch (error) {
      keywordMessage.textContent = error.message;
      keywordMessage.hidden = false;
    }
    keywordInput.focus();
  });

  desktopToggle.addEventListener('click', async () => {
    const before = tracking.desktop && Notification.permission === 'granted';
    const enabled = !before && (Notification.permission === 'granted'
      || await Notification.requestPermission().catch(() => 'denied') === 'granted');
    await updateTracking(state => ({ ...state, desktop: enabled }));
  });

  byId('mark-read').addEventListener('click', () => {
    void updateTracking(state => ({ ...state, unread: 0 }));
  });
  keywordInput.addEventListener('input', () => { keywordMessage.hidden = true; });
  refresh.addEventListener('click', () => { void loadFeed(true); });
  window.addEventListener('storage', event => {
    if (event.key === STORE_KEY) {
      tracking = loadTracking(tracking);
      renderKeywords();
      renderFeed();
    }
  });
  renderKeywords();
}
search.addEventListener('input', () => {
  limit = PAGE_SIZE;
  renderFeed();
});
for (const control of [hideEnded, hideEvents, hideHousehold]) {
  control.addEventListener('change', () => {
    limit = PAGE_SIZE;
    renderFeed();
  });
}
for (const button of categories) {
  button.addEventListener('click', () => {
    categoryFilter = button.dataset.category;
    for (const category of categories) category.setAttribute('aria-pressed', String(category === button));
    limit = PAGE_SIZE;
    renderFeed();
  });
}
for (const button of dealViews) button.addEventListener('click', () => selectDealView(button.dataset.dealView));
emptyShowList.addEventListener('click', () => {
  selectDealView('list');
  dealViews.find(button => button.dataset.dealView === 'list').focus();
});
for (const button of filters) {
  button.addEventListener('click', () => {
    sourceFilter = button.dataset.filter;
    limit = PAGE_SIZE;
    renderFeed();
  });
}
byId('show-more').addEventListener('click', () => {
  limit += PAGE_SIZE;
  renderFeed();
});
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'visible') {
    if (!publicView) renderKeywords();
    void loadFeed();
  }
});

if (tossPriceDialog) {
  const chart = byId('toss-price-chart');
  byId('toss-price-previous').addEventListener('click', () => selectTossPrice(tossPriceIndex - 1));
  byId('toss-price-next').addEventListener('click', () => selectTossPrice(tossPriceIndex + 1));
  chart.addEventListener('pointermove', event => {
    if (event.pointerType === 'mouse') selectTossPriceAt(event.offsetX);
  });
  chart.addEventListener('pointerup', event => {
    if (event.isPrimary && event.button === 0) selectTossPriceAt(event.offsetX);
  });
  chart.addEventListener('keydown', event => {
    const targets = {
      ArrowLeft: tossPriceIndex - 1, ArrowDown: tossPriceIndex - 1,
      ArrowRight: tossPriceIndex + 1, ArrowUp: tossPriceIndex + 1,
      Home: 0, End: (tossPriceHistory?.chart.length ?? 1) - 1,
    };
    if (!Object.hasOwn(targets, event.key)) return;
    event.preventDefault();
    selectTossPrice(targets[event.key]);
  });
  new ResizeObserver(drawTossPriceChart).observe(chart);
  tossPriceDialog.addEventListener('close', () => {
    if (tossPriceDialog.open) return;
    tossPriceRequest?.abort();
    tossPriceHistory = undefined;
  });
}

void loadFeed();
setInterval(() => { void loadFeed(); }, 15_000);
