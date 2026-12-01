const HISTORY_LIMIT = 30;
const SEEN_LIMIT = 1800;
const END_WORDS = '품절|종료|마감|판매\\s*종료|딜\\s*종료';
const ENDED_TAG = '\\[(?:' + END_WORDS + ')\\]';
const ENDED_TITLE = new RegExp('^(?:' + ENDED_TAG + '|(?:' + END_WORDS + ')\\s*:)|(?:'
  + ENDED_TAG + '|\\((?:' + END_WORDS + ')\\))$', 'u');
const REWARD_CATEGORY = /^\[(?:포인트|포인트\/래플|래플)\]/u;
const REWARD_EVENT = /^(?:포인트\s*(?:적립|지급|이벤트)|(?:네이버페이|n페이)\s*(?:포인트\s*)?(?:적립|받기)|출석\s*체크|클릭\s*이벤트|룰렛\s*이벤트|(?:경품|포인트)\s*응모|래플)/iu;

export function defaultTracking() {
  return { initialized: false, keywords: [], seen: [], history: [], unread: 0, desktop: false };
}

export function normalizeKeyword(keyword) {
  return keyword.normalize('NFKC').toLowerCase().replace(/\s+/gu, '');
}

export function matchingKeywords(keywords, post, after = 0) {
  const title = normalizeKeyword(post.title);
  const postedAt = Date.parse(post.postedAt);
  return keywords.filter(rule => {
    const needle = normalizeKeyword(rule.label);
    return needle && postedAt >= Math.max(rule.addedAt, after) && title.includes(needle);
  }).map(rule => rule.label);
}

export function isMarkedEnded(post) {
  return ENDED_TITLE.test(post.title.normalize('NFKC').trim());
}

export function isRewardEvent(post) {
  const title = post.title.normalize('NFKC').trim();
  return REWARD_CATEGORY.test(title) || REWARD_EVENT.test(title.replace(/^\[[^\]]+\]\s*/u, ''));
}

export function trackDeals(tracking, deals) {
  const seen = new Set(tracking.seen);
  const knownSources = new Set(tracking.seen.map(id => id.split(':', 1)[0]));
  const lastCheck = Date.parse(tracking.checkedAt) || 0;
  const seenNow = new Set();
  const fresh = [];

  for (const deal of deals) {
    for (const post of deal.posts) seenNow.add(post.id);
    if (!tracking.initialized || deal.posts.some(post => seen.has(post.id))) continue;

    for (const post of deal.posts) {
      if (isMarkedEnded(post) || isRewardEvent(post)) continue;
      const after = knownSources.has(post.source) ? 0 : lastCheck;
      const keywords = matchingKeywords(tracking.keywords, post, after);
      if (!keywords.length) continue;
      fresh.push({ post, keywords });
      break;
    }
  }

  return {
    fresh,
    tracking: {
      ...tracking,
      initialized: true,
      seen: [...new Set([...seenNow, ...seen])].slice(0, SEEN_LIMIT),
      history: [...fresh, ...tracking.history].slice(0, HISTORY_LIMIT),
      unread: Math.min(HISTORY_LIMIT, tracking.unread + fresh.length),
    },
  };
}
