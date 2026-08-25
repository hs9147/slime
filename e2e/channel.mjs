/**
 * 종단 검증 — 브라우저가 실제 채널로 Hub에 붙는 것을 확인한다.
 *
 * 단위 테스트가 덮지 못하는 자리만 본다: 번들·타이머·DOM 배선. 이 셋은 함께
 * 조용히 실패한다 — 렌더러 테스트가 모두 통과하는데도 화면에는 옛 번들이 떠 있는
 * 상황이 실제로 있었다. Hub 프로토콜 자체는 `ChannelProtocolTest`가 본다.
 *
 * 실행: node e2e/channel.mjs   (저장소 루트 기준. Hub는 이 스크립트가 띄운다)
 */
import { spawn } from 'node:child_process';
import { chromium } from 'playwright';

const PORT = Number(process.env.SLIME_PORT ?? 8099);
const BASE = `http://localhost:${PORT}`;

/**
 * **채널이 토큰 없이는 열리지 않는다** (society Hub, 2026-08-24).
 * `hub-dev`는 대역이라 값을 **검사하지 않지만**, 렌더러는 값이 없으면 **붙지 않는다.**
 *
 * **컨텍스트마다 심는다.** 페이지 하나에만 심으면 새 컨텍스트에서 만든 페이지가
 * 조용히 연결 없이 뜨고, 증상은 *"렌더링이 안 된다"*로 나와 원인이 멀어진다.
 */
const injectToken = (target) =>
  target.addInitScript(() => { window.__slimeToken = 'e2e.dev.token'; });
// 리스를 줄여 T-60초 경고 전이를 초 단위로 본다. 60초보다 커야 "경고 없음 → 경고"가 생긴다.
const LEASE_MS = 70_000;

const failures = [];
let checks = 0;

function check(name, condition, detail = '') {
  checks += 1;
  if (condition) {
    console.log(`ok   ${name}`);
  } else {
    failures.push(`${name}${detail ? ` — ${detail}` : ''}`);
    console.log(`FAIL ${name}${detail ? ` — ${detail}` : ''}`);
  }
}

async function waitForServer(url, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const res = await fetch(url);
      if (res.ok) return;
    } catch {
      // 아직 안 떴다
    }
    await new Promise((r) => setTimeout(r, 500));
  }
  throw new Error(`Hub가 ${timeoutMs}ms 안에 뜨지 않았다: ${url}`);
}

function startHub() {
  const hub = spawn(
    './gradlew',
    [
      ':hub-dev:run',
      '-q',
      '--console=plain',
      `-Dslime.port=${PORT}`,
      `-Dslime.lease=${LEASE_MS}`,
    ],
    { stdio: ['ignore', 'inherit', 'inherit'] },
  );
  hub.on('exit', (code) => {
    if (code !== null && code !== 0 && !hub.killed) {
      console.error(`Hub가 코드 ${code}로 종료됐다`);
    }
  });
  return hub;
}

async function run(page) {
  const sent = [];
  page.on('websocket', (ws) => ws.on('framesent', (f) => sent.push(f.payload)));
  const received = [];
  page.on('websocket', (ws) =>
    ws.on('framereceived', (f) => {
      const type = JSON.parse(f.payload).type;
      received.push(type);
    }),
  );

  // 헤드리스에는 음성 엔진이 없다 — 발화 호출 자체를 기록해 확인한다
  await injectToken(page);
  await page.addInitScript(() => {
    window.__spoken = [];
    const synth = window.speechSynthesis;
    if (synth) synth.speak = (u) => window.__spoken.push({ text: u.text, lang: u.lang });
    // 계획 사이 형태 전환이 실제로 시작되는지도 호출로 기록한다
    window.__morphs = 0;
    const svt = document.startViewTransition?.bind(document);
    if (svt) {
      document.startViewTransition = (cb) => { window.__morphs += 1; return svt(cb); };
    }

    // 헤드리스에는 인식 엔진도 없다. 발화 기록과 같은 방식으로 **마이크가 열린 사실**과
    // 설정을 기록하고, 들려준 말을 밀어 넣을 손잡이(`window.__speak`)를 남긴다.
    window.__vibrated = [];
    if (navigator.vibrate) {
      navigator.vibrate = (ms) => { window.__vibrated.push(ms); return true; };
    } else {
      Object.defineProperty(navigator, 'vibrate', {
        value: (ms) => { window.__vibrated.push(ms); return true; },
        configurable: true,
      });
    }
    window.__recognition = { started: 0, stopped: 0, lang: null, processLocally: null };
    class FakeRecognition {
      constructor() {
        this.lang = ''; this.continuous = false;
        this.interimResults = false; this.processLocally = false;
      }
      start() {
        window.__recognition.started += 1;
        window.__recognition.lang = this.lang;
        window.__recognition.processLocally = this.processLocally;
        window.__speak = (transcript, confidence = 0.9) => {
          this.onresult?.({ resultIndex: 0, results: [[{ transcript, confidence }]] });
        };
      }
      stop() { window.__recognition.stopped += 1; window.__speak = undefined; }
    }
    window.SpeechRecognition = FakeRecognition;
  });

  await page.goto(`${BASE}/index.html`);
  await page.waitForSelector('#app .ui-plan');

  // 1. 렌더 컨텍스트가 계획보다 먼저 온다 (hub-dev/README.md의 순서 보장)
  check(
    '렌더 컨텍스트가 계획보다 먼저 도착',
    received.indexOf('slime.render.context') < received.indexOf('slime.ui-plan'),
    received.slice(0, 5).join(' → '),
  );

  // 2. 계획이 실제로 그려진다 — 방어선에 거부당하면 여기서 걸린다
  check('계획 거부 없음', (await page.locator('#app .plan-rejected').count()) === 0);
  check('행동이 활성 상태', await page.locator('#app .semantic-action').first().isEnabled());

  // 2-0. 연결된 채널이 메뉴가 된다 (IR-11·IR-13 ①).
  //      목록만 그리고 고르면 아무 일도 안 일어나면 그것은 메뉴가 아니라 메뉴 그림이다 —
  //      그래서 표시가 아니라 "고르면 계획이 바뀌는가"를 본다.
  await page.waitForSelector('#menu .menu-item');
  const menuCount = await page.locator('#menu .menu-item').count();
  check('연결된 채널이 메뉴로 선다', menuCount === 5, `${menuCount}칸`);
  check(
    '고른 칸이 보조 기술에도 드러난다',
    (await page.getAttribute('#menu .menu-item[data-channel-id="ch.society"]', 'aria-selected'))
      === 'true',
  );
  check(
    '메뉴가 분류를 말로 바꾸지 않는다',
    (await page.getAttribute('#menu .menu-item[data-channel-id="ch.guild"]', 'data-kind')) === 'C4'
      && !(await page.textContent('#menu')).includes('길드 채널'),
  );
  {
    const before = await page.textContent('#app .ui-plan');
    await page.locator('#menu .menu-item[data-channel-id="ch.mentor"]').click();
    await page.locator('#app .ui-plan', { hasText: 'mentor 조언' }).waitFor({ timeout: 5_000 });
    check('메뉴를 고르면 계획이 실제로 바뀐다', true);
    check('바뀌기 전 내용이 남아 있지 않다', !before.includes('mentor 조언'));
    check(
      '선택 표시가 따라 옮겨간다',
      (await page.getAttribute('#menu .menu-item[data-channel-id="ch.mentor"]', 'aria-selected'))
        === 'true'
        && (await page.getAttribute('#menu .menu-item[data-channel-id="ch.society"]', 'aria-selected'))
          === 'false',
    );
    // 채널은 되돌리기 스냅샷 안에 있다 — 메뉴 이동도 되돌아와야 화면이 사실을 말한다
    await page.locator('#app .undo').click();
    await page.locator('#app .ui-plan', { hasText: '여행 일정 후보 비교' }).waitFor({ timeout: 5_000 });
    check(
      '원래대로가 메뉴 선택까지 되돌린다',
      (await page.getAttribute('#menu .menu-item[data-channel-id="ch.society"]', 'aria-selected'))
        === 'true',
    );
  }

  // 2-1. 에이전트가 낸 조각에는 등급·판정 시점·부담 파티가 함께 나온다 (K-1·G-8).
  //      계약이 요구해도 화면에 안 나오면 지킨 것이 아니다.
  const trust = await page.textContent('#app .agent-trust');
  check('등급 표시 문자열이 나온다', /공인|등록/.test(trust), trust);
  check('판정 시점이 함께 나온다', /판정/.test(trust), trust);
  check('부담 파티가 나온다', /비용/.test(trust), trust);
  check(
    '등급 값은 계약의 말로 남는다',
    ['certified', 'registered'].includes(
      await page.getAttribute('#app .agent-tier', 'data-tier'),
    ),
  );
  // 두 등급이 실제로 구분돼 나온다 — 하나로 뭉치면 화면이 거짓을 말한다
  const tiers = await page.$$eval('#app .agent-tier', (els) =>
    [...new Set(els.map((e) => e.dataset.tier))].sort(),
  );
  check('등록과 공인이 구분된다', tiers.length === 2, tiers.join(','));

  // 3. 작성 영역은 미전송 입력의 운명을 밝힌다
  const note = await page.textContent('#app .draft-note');
  check(
    '보관 상한이 문구에 있다',
    /\d+시간까지 임시 저장됩니다/.test(note),
    note,
  );

  // 4. 입력이 멈추면 체크포인트가 나간다 (IDLE_DEBOUNCE_MS = 2초)
  await page.fill('#app .compose-field', '내일 아침에 이어서 쓰겠습니다');
  await page.waitForTimeout(3_000);
  const checkpoints = sent.filter((s) => s.includes('slime.draft.checkpoint'));
  check('입력 정지 후 체크포인트 송신', checkpoints.length >= 1, `${checkpoints.length}건`);

  // 5. 다시 계획해도 로컬 입력이 남는다 — 서버 사본은 로컬보다 오래됐다
  await page.locator('#toggle-walking').check();
  // 워치 면은 언제나 summary라 면을 좁히지 않으면 이 기다림이 즉시 끝난다 —
  // 웹 면이 다시 그려지기 전에 아래 검사가 돌아 CI에서만 깨졌다.
  await page.waitForSelector('#app [data-density="summary"]');
  check(
    '재계획 후에도 작성 영역이 남는다',
    (await page.locator('#app .compose-field').count()) === 1,
  );
  check(
    '재계획 후에도 입력이 남는다',
    (await page.inputValue('#app .compose-field')) === '내일 아침에 이어서 쓰겠습니다',
  );
  check(
    '변경 이유가 표시된다',
    (await page.textContent('#app .explanation')).includes('걷는 중'),
  );
  // 5-0. 계획이 바뀔 때 화면이 흘러 옮겨간다 — 형태 전환이 실제로 시작됐다.
  //      (첫 도착은 옮겨올 옛 화면이 없으므로 전환하지 않는다 — 그래서 재계획 뒤에 본다)
  check(
    '재계획이 형태 전환으로 그려진다',
    (await page.evaluate(() => window.__morphs)) >= 1,
    `${await page.evaluate(() => window.__morphs)}회`,
  );
  await page.locator('#toggle-walking').uncheck();
  await page.waitForTimeout(500);

  // 5-1. "원래대로"가 실제로 되돌린다.
  //      표시만 검사하면 토큰을 안 보내도 통과한다 — 실제로 눌러 결과를 본다.
  await page.locator('#toggle-bystander').check();
  await page.waitForSelector('#app .pattern-privacyveil');
  check('가림 전환', true);
  await page.locator('#app .undo').click();
  await page.waitForSelector('#app section[data-component-id="optionComparison"].pattern-detail', {
    timeout: 5_000,
  });
  check('원래대로가 걷기 아닌 원인도 되돌린다', true);
  check(
    '되돌린 뒤 맥락 표시가 어긋나지 않는다',
    !(await page.isChecked('#toggle-bystander')),
  );

  // 5-2. 수단이 음성으로 바뀌면 실제로 읽는다.
  //      읽지 않으면서 "음성으로 안내 중"이라 적으면 화면을 못 보는 사용자에게 거짓말이다.
  await page.locator('#toggle-eyesbusy').check();
  await page.waitForSelector('#app .modality-notice');
  const spoken = await page.evaluate(() => window.__spoken ?? []);
  check('음성 수단이 실제로 발화한다', spoken.length > 0, `${spoken.length}건`);
  check('발화 언어가 지정된다', spoken[0]?.lang === 'ko-KR', spoken[0]?.lang);
  // 화면을 볼 수 없어 수단이 바뀐 사용자에게 음성은 유일한 통로다 —
  // 화면에 적힌 등급·시점·부담 파티가 여기서 빠지면 그 사용자에게는 사라진 것이다.
  const utterance = spoken.map((s) => s.text).join(' ');
  check('낭독에 등급이 들어간다', /공인|등록/.test(utterance), utterance.slice(0, 80));
  check('낭독에 판정 시점이 들어간다', /판정/.test(utterance), utterance.slice(0, 80));
  check('낭독에 부담 파티가 들어간다', /비용은/.test(utterance), utterance.slice(0, 80));
  await page.locator('#toggle-eyesbusy').uncheck();
  await page.waitForTimeout(600);

  // 5-2b. 손을 쓸 수 없으면 행동은 «불리는 것»이 된다 (nontouch-input.md).
  //       마이크는 그 맥락이 설 때만 열리고 사라지면 닫힌다 — 웹에는 깨우는 말이
  //       없으므로 **계획이 곧 경계다**(Main.kt listenIfPlanned).
  await page.locator('#toggle-nohands').check();
  await page.waitForSelector('#app [data-voice-phrase]');
  const mic = await page.evaluate(() => window.__recognition);
  check('손을 못 쓰면 마이크가 열린다', mic.started > 0, `${mic.started}회`);
  check('인식 언어가 지정된다', mic.lang === 'ko-KR', mic.lang);
  // 축 나-1 확정: 원문 오디오는 기기를 떠나지 않는다. 기본값이 false라 명시해야 한다.
  check('기기 안에서 인식한다', mic.processLocally === true, `${mic.processLocally}`);
  check('버튼은 그대로 남는다', (await page.locator('#app .semantic-action').count()) > 0);
  check('말할 낱말이 화면에 보인다', (await page.locator('#app .voice-hint').count()) > 0);

  // 들은 말이 행동이 된다. 여기가 끊겨 있으면 위의 전부가 장식이다.
  // **송신 프레임으로 센다** — `slime.user.action`은 보내는 것이라 `received`에 없다.
  const actionsSent = () => sent.filter((f) => f.includes('"slime.user.action"')).length;
  const phrase = await page.locator('#app [data-voice-phrase]').first()
    .getAttribute('data-voice-phrase');
  const beforeSpeak = actionsSent();
  await page.evaluate((p) => window.__speak(p), phrase);
  await page.waitForTimeout(400);
  check('들은 말이 행동으로 간다', actionsSent() > beforeSpeak, phrase);

  // §2.3 — 문장이 나왔다는 것은 알아들었다는 뜻이 아니다. 확신도가 낮으면 실행하지 않는다.
  const before = actionsSent();
  await page.evaluate((p) => window.__speak(p, 0.2), phrase);
  await page.waitForTimeout(400);
  check('확신 없는 받아쓰기는 실행하지 않는다', actionsSent() === before, `${before}건 유지`);

  // §2.2 — 화면에 없는 말은 갈 곳이 없다. 자유 발화를 명령으로 바꾸지 않는다.
  await page.evaluate(() => window.__speak('아무 말이나 합니다'));
  await page.waitForTimeout(400);
  check('화면에 없는 말은 실행하지 않는다', actionsSent() === before, `${before}건 유지`);

  // 5-2c. 고위험 확인은 **실행과 다른 채널로 되읽는다** (§2.1).
  //       음성으로 부른 것을 음성으로 되읽으면 오인식의 원인이 두 번 작동한다.
  await page.evaluate(() => { window.__vibrated.length = 0; });
  await page.locator('#toggle-risk').check();
  await page.waitForSelector('#app .confirm-banner');
  const via = await page.locator('#app .confirm-banner').getAttribute('data-confirm-via');
  check('음성 실행의 확인은 진동으로 되읽는다', via === 'haptic', via);
  check('되읽기가 실제로 울린다', (await page.evaluate(() => window.__vibrated)).length > 0);
  // §2.4 — 진동은 절반만 닫는다. 응답할 낱말이 없으면 관문이 벽이 된다.
  check(
    '손 없이 답할 낱말이 있다',
    (await page.locator('#app .confirm-banner .voice-hint').count()) > 0,
  );

  // §2.2 — 명시적 긍정만 통과한다. 애매한 말은 관문을 열지 않는다.
  const beforeConfirm = sent.filter((f) => f.includes('"confirm"')).length;
  await page.evaluate(() => window.__speak('글쎄요'));
  await page.waitForTimeout(400);
  check(
    '애매한 말은 확인이 되지 않는다',
    sent.filter((f) => f.includes('"confirm"')).length === beforeConfirm,
    `${beforeConfirm}건 유지`,
  );
  // 관문 앞에서는 행동도 받지 않는다 — 받으면 확인을 건너뛰는 길이 생긴다.
  const beforeGate = actionsSent();
  await page.evaluate((p) => window.__speak(p), phrase);
  await page.waitForTimeout(400);
  check('관문 앞에서는 행동이 실행되지 않는다', actionsSent() === beforeGate, `${beforeGate}건 유지`);

  await page.evaluate(() => window.__speak('확인'));
  await page.waitForTimeout(400);
  check(
    '음성으로 확인하면 관문이 열린다',
    sent.filter((f) => f.includes('"confirm"')).length > beforeConfirm,
  );
  await page.locator('#toggle-risk').uncheck();
  await page.waitForTimeout(600);

  // 맥락이 사라지면 마이크가 닫힌다 — 열어 둔 채로 두지 않는 것이 유일한 경계다.
  await page.locator('#toggle-nohands').uncheck();
  await page.waitForTimeout(600);
  const micAfter = await page.evaluate(() => window.__recognition);
  check('맥락이 사라지면 마이크가 닫힌다', micAfter.stopped > 0, `${micAfter.stopped}회`);

  // 5-3. 정책이 변경을 막아도 하던 화면은 남는다.
  //      판단이 불확실한 고위험 변경은 보류된다 — 실제로 차단이 나는 조합이다.
  await page.locator('#toggle-risk').check();
  await page.waitForTimeout(700);
  await page.locator('#toggle-walking').check();
  await page.locator('#toggle-uncertain').check();
  await page.waitForSelector('#app .blocked-notice', { timeout: 5_000 });
  check('막혀도 하던 화면이 남는다', (await page.locator('#app .ui-plan').count()) === 1);
  check('막힌 이유를 말한다', (await page.textContent('#app .blocked-notice')).includes('불확실'));
  await page.locator('#toggle-uncertain').uncheck();
  await page.locator('#toggle-walking').uncheck();
  await page.locator('#toggle-risk').uncheck();
  await page.waitForTimeout(700);

  // 6. 다른 기기가 가져가면 조작이 막히고 되찾을 길이 제시된다.
  //    알림 면에는 행동을 아예 싣지 않는다 — 누를 수 없는 버튼은 소음이다.
  await page.locator('#toggle-observe').check();
  await page.waitForSelector('#app .observe-notice');
  check('관찰 상태에는 행동이 없다', (await page.locator('#app .semantic-action').count()) === 0);
  check(
    '관찰 상태에서 작성 불가',
    await page.locator('#app .compose-field').first().isDisabled(),
  );
  check('가져오기 제시', (await page.locator('#app [data-takeover]').count()) > 0);
  await page.locator('#app [data-takeover]').first().click();
  await page.waitForSelector('#app .semantic-action');
  check('되찾으면 다시 조작 가능', await page.locator('#app .semantic-action').first().isEnabled());

  // 6-1. 표면 특성은 렌더러가 스스로 파악한다 — 계획이 관여하지 않는 층이다.
  //      스타일을 함께 내보내지 않으면 계획이 정한 등급이 아무 효과가 없다.
  const probe = async (opts) => {
    const ctx = await page.context().browser().newContext(opts);
    await injectToken(ctx);
    const q = await ctx.newPage();
    await q.goto(`${BASE}/index.html`);
    await q.waitForSelector('#app .semantic-action');
    const out = await q.evaluate(() => {
      const e = document.querySelector('#app .semantic-action');
      return {
        h: Math.round(e.getBoundingClientRect().height),
        bg: getComputedStyle(e).backgroundColor,
        body: getComputedStyle(document.body).backgroundColor,
        overflow: document.documentElement.scrollWidth > window.innerWidth,
      };
    });
    await ctx.close();
    return out;
  };
  const mouse = await probe({ viewport: { width: 1280, height: 900 } });
  const touch = await probe({ viewport: { width: 1280, height: 900 }, hasTouch: true, isMobile: true });
  const dark = await probe({ colorScheme: 'dark' });
  const narrow = await probe({ viewport: { width: 375, height: 812 } });

  check('기본 목표가 44px 이상', mouse.h >= 44, `${mouse.h}px`);
  check('터치 표면은 더 크게 잡는다', touch.h > mouse.h, `${mouse.h} → ${touch.h}`);
  check('다크 모드를 스스로 따른다', dark.bg !== mouse.bg && dark.body !== 'rgb(255, 255, 255)', dark.body);
  check('좁은 화면에서 가로 스크롤이 없다', !narrow.overflow);

  // 6-1a. 움직임을 줄여 달라는 것도 표면 특성이다 — 형태 전환·입장·마이크로 모션이
  //       전부 멈춘다. 접근성 설정은 하드 제약이므로 이것도 표시만이 아니라 동작으로 본다.
  {
    const ctx = await page.context().browser().newContext({ reducedMotion: 'reduce' });
    await injectToken(ctx);
    const q = await ctx.newPage();
    await q.addInitScript(() => {
      window.__morphs = 0;
      const svt = document.startViewTransition?.bind(document);
      if (svt) {
        document.startViewTransition = (cb) => { window.__morphs += 1; return svt(cb); };
      }
    });
    await q.goto(`${BASE}/index.html`);
    await q.waitForSelector('#app .ui-plan');
    await q.locator('#toggle-walking').check();
    await q.locator('#app .explanation', { hasText: '걷는 중' }).waitFor({ timeout: 5_000 });
    check('모션 감소면 형태 전환을 생략한다', (await q.evaluate(() => window.__morphs)) === 0);
    check(
      '모션 감소면 입장·크기 전환도 멈춘다',
      await q.evaluate(() => {
        const section = document.querySelector('#app .ui-plan section');
        const action = document.querySelector('#app .semantic-action');
        return getComputedStyle(section).animationName === 'none'
          && getComputedStyle(action).transitionDuration.split(',').every((d) => parseFloat(d) === 0);
      }),
    );
    await ctx.close();
  }

  // 6-2. 사용자가 화면을 고정하면 맥락 적응이 멈추되, 보호는 그대로다.
  await page.locator('#toggle-fixed').check();
  await page.waitForTimeout(700);
  await page.locator('#toggle-walking').check();
  // 밀도는 고정 상태에서 이미 standard다 — 그것을 기다리면 걷기 재계획 전에 끝난다.
  // 이번 변경으로 실제로 달라지는 것(설명)을 기다려야 경쟁이 없다.
  await page.locator('#app .explanation', { hasText: '고정 설정' }).waitFor({ timeout: 5_000 });
  check('고정 중임을 말한다', true);
  check(
    '고정하면 맥락이 밀도를 못 바꾼다',
    (await page.getAttribute('#app section[data-component-id="optionComparison"]', 'data-density'))
      === 'standard',
  );
  await page.locator('#toggle-bystander').check();
  await page.waitForSelector('#app .pattern-privacyveil', { timeout: 5_000 });
  check('고정이 프라이버시 보호를 끄지 않는다', true);
  await page.locator('#toggle-bystander').uncheck();
  await page.locator('#toggle-walking').uncheck();
  await page.locator('#toggle-fixed').uncheck();
  await page.waitForTimeout(700);

  // 7. 보관하지 않는 표면: 하트비트가 끊기면 만료 전에 알린다
  await page.locator('#toggle-evalform').check();
  await page.waitForTimeout(500);
  check(
    '미보관 표면임을 상시 표시',
    (await page.textContent('#app .draft-note')).includes('임시 저장되지 않습니다'),
  );
  await page.fill('#app .compose-field', '평가 초안');
  check('경고는 아직 없다', (await page.locator('#app .draft-loss-warning').count()) === 0);

  await page.locator('#toggle-sleep').check(); // 배경 탭 재현
  const warnedAt = Date.now();
  await page.waitForSelector('#app .draft-loss-warning', { timeout: LEASE_MS });
  const elapsed = (Date.now() - warnedAt) / 1000;
  check(
    `만료 60초 전에 경고 (${elapsed.toFixed(0)}초 뒤 등장)`,
    elapsed < LEASE_MS / 1000,
  );
  check(
    '경고가 사전 행동을 요구한다',
    (await page.textContent('#app .draft-loss-warning')).includes('지금 제출하거나'),
  );
  check('경고 중에도 입력은 남아 있다', (await page.inputValue('#app .compose-field')) === '평가 초안');
}

const hub = startHub();
let browser;
try {
  await waitForServer(`${BASE}/index.html`, 120_000);
  browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH || undefined });
  const page = await browser.newPage();
  page.on('pageerror', (e) => failures.push(`페이지 예외: ${e}`));
  await run(page);
} finally {
  await browser?.close();
  hub.kill('SIGTERM');
}

console.log(`\n${checks - failures.length}/${checks} 통과`);
if (failures.length > 0) {
  console.error('\n실패:');
  failures.forEach((f) => console.error(`  - ${f}`));
  process.exit(1);
}
