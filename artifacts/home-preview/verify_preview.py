"""Render and check the standalone homepage prototype using local Chrome."""
from pathlib import Path
import json
from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parent
HTML = ROOT / 'index.html'
CHROME = r'C:\Program Files\Google\Chrome\Application\chrome.exe'
errors = []
checks = []

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=CHROME, headless=True)
    page = browser.new_page(viewport={'width': 1440, 'height': 1000}, device_scale_factor=1)
    page.on('pageerror', lambda error: errors.append(str(error)))
    page.on('console', lambda message: errors.append(message.text) if message.type == 'error' else None)
    page.goto(HTML.as_uri())
    page.wait_for_function('window.__ready === true')
    assert page.locator('#queueCount').inner_text() == '2/12'
    assert page.locator('input[type=range]').count() == 1
    assert page.locator('.queue-count input,.queue-count progress').count() == 0
    assert page.locator('img').evaluate_all('(images) => images.every(image => image.complete && image.naturalWidth > 0)')
    checks.append('Initial count is 2/12; one timeline; embedded logo loads')
    page.screenshot(path=str(ROOT / 'home-preview-page.png'), full_page=True)

    for size, expected_side, expected_main in [('compact',168,200),('standard',200,232),('roomy',224,256)]:
        page.locator(f'[data-size="{size}"]').click()
        dimensions = page.locator('.transport-button').evaluate_all('''buttons => buttons.map(button => {
            const cs = getComputedStyle(button);
            return {width: parseFloat(cs.width), height: parseFloat(cs.height), radius: cs.borderRadius};
        })''')
        assert dimensions[0]['width'] == expected_side
        assert dimensions[1]['width'] == expected_main
        assert all(item['width'] == item['height'] and item['radius'] == '50%' for item in dimensions)
        assert page.locator('.size-option[aria-pressed="true"]').count() == 1
    checks.append('All three size variants use three true circles')
    page.locator('[data-size="standard"]').click()

    page.locator('#playButton').click()
    assert page.locator('#playLabel').inner_text() == '暂停'
    assert page.locator('#status').inner_text() == '正在播放'
    page.locator('#playButton').click()
    assert page.locator('#playLabel').inner_text() == '播放'
    assert page.locator('#status').inner_text() == '已暂停'
    page.locator('#nextButton').click()
    assert page.locator('#queueCount').inner_text() == '3/12'
    assert page.locator('#songTitle').inner_text() == '向海而行'
    page.locator('#previousButton').click()
    assert page.locator('#queueCount').inner_text() == '2/12'
    page.locator('#seek').fill('100')
    assert page.locator('#elapsed').inner_text() == '1:40'
    checks.append('Play/pause, next/previous, count update, and seeking work')

    for kind, title in [('library','音乐库'),('queue','播放队列'),('settings','连接设置')]:
        page.locator(f'[data-panel="{kind}"]').click()
        assert page.locator('#sheet').is_visible()
        assert page.locator('#panelTitle').inner_text() == title
        page.keyboard.press('Escape')
        assert not page.locator('#sheet').is_visible()
        assert page.locator(f'[data-panel="{kind}"]').evaluate('(element) => element === document.activeElement')
    page.locator('[data-panel="queue"]').click()
    page.locator('.track-row').nth(11).click()
    assert page.locator('#queueCount').inner_text() == '12/12'
    page.locator('#nextButton').click()
    assert page.locator('#queueCount').inner_text() == '1/12'
    page.locator('#previousButton').click()
    assert page.locator('#queueCount').inner_text() == '12/12'
    checks.append('Navigation panels, Escape/focus restore, track selection, and queue wrap work')

    page.reload()
    page.wait_for_function('window.__ready === true')
    for width, height in [(1920,1080),(1365,768),(1024,600),(800,480),(390,844)]:
        page.set_viewport_size({'width':width,'height':height})
        page.wait_for_function('Math.abs(document.querySelector("#screen").getBoundingClientRect().width-document.querySelector("#frame").clientWidth)<1')
        assert page.evaluate('document.documentElement.scrollWidth <= innerWidth')
        geometry = page.evaluate('''() => {
          const frame=document.querySelector('#frame').getBoundingClientRect();
          const buttons=[...document.querySelectorAll('.transport-button')].map(el=>el.getBoundingClientRect());
          const count=document.querySelector('#queueCount').getBoundingClientRect();
          return {allInside:buttons.every(r=>r.left>=frame.left && r.right<=frame.right && r.top>=frame.top && r.bottom<=frame.bottom),
            separate:buttons[0].right<buttons[1].left && buttons[1].right<buttons[2].left,
            footerInside:count.bottom<=frame.bottom,
            pageFits:document.documentElement.scrollHeight<=innerHeight,
            minButton:Math.min(...buttons.map(r=>r.width))};
        }''')
        assert geometry['allInside'] and geometry['separate'] and geometry['footerInside']
        assert geometry['pageFits'], (width,height,geometry)
        assert geometry['minButton'] >= 44
        checks.append(f'Viewport {width}x{height}: no overflow, circles and count fit, targets >=44px')

    page.set_viewport_size({'width':1365,'height':768})
    page.locator('#focusButton').click()
    assert page.locator('body').evaluate('(element) => element.classList.contains("focus-mode")')
    page.wait_for_function('Math.abs(document.querySelector("#screen").getBoundingClientRect().width-document.querySelector("#frame").clientWidth)<1')
    page.screenshot(path=str(ROOT / 'home-circular-standard.png'), animations='disabled', style='#exitFocus{visibility:hidden!important;}')
    page.keyboard.press('Escape')
    assert not page.locator('body').evaluate('(element) => element.classList.contains("focus-mode")')
    checks.append('Focus preview and Escape exit work')

    page.emulate_media(reduced_motion='reduce')
    assert page.locator('#playButton').evaluate('(element) => getComputedStyle(element).transitionDuration') == '0s'
    checks.append('Reduced motion is supported')
    browser.close()

assert not errors, errors
report = {'status':'passed','checks':checks,'consoleErrors':errors,'html':str(HTML)}
(ROOT / 'validation.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
print(json.dumps(report, ensure_ascii=False, indent=2))
