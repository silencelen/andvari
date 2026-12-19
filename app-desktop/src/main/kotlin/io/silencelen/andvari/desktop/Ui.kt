package io.silencelen.andvari.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

// What is left of the old path's screens (removed with the onboarding and trust overhaul; the new path is in
// `trust/`). Two pieces stay here, in this file, because tests in other modules read this file by path:
// - web/src/ui/brand-assets.test.ts reads [BrandRune]'s points and [WORDMARK_PATH];
// - web/src/ui/clipboard.test.ts reads the `CLIPBOARD_COPY_FAILED` declaration.
// Move either only together with that test.

/**
 * The brand's rune (ᛅ, long-branch ár) as path geometry: the runic codepoint renders as tofu wherever no installed font
 * covers the Runic block. Two filled bands cut as a carver cuts them, the falling stroke first and the stave over it,
 * in a 24-unit box, in the caller's color. The points are assets/brand/andvari-rune.svg's. Purely decorative.
 */
@Composable
internal fun BrandRune(size: Dp = 40.dp, color: Color = MaterialTheme.colorScheme.primary) {
    Canvas(Modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val fall = Path().apply {
            moveTo(4.85f * u, 6.768f * u); lineTo(19.15f * u, 13.368f * u); lineTo(19.15f * u, 16.232f * u); lineTo(4.85f * u, 9.632f * u); close()
        }
        val stave = Path().apply {
            moveTo(10.7f * u, 2.35f * u); lineTo(13.3f * u, 3.55f * u); lineTo(13.3f * u, 21.25f * u); lineTo(10.7f * u, 20.05f * u); close()
        }
        drawPath(fall, color)
        drawPath(stave, color)
    }
}

/** The drawn name's box (assets/brand/wordmark.svg): 3017 by 980 units, 1000 to the em, the baseline 740 units down. */
private const val WORDMARK_WIDTH = 3017f
private const val WORDMARK_HEIGHT = 980f
private const val WORDMARK_BASELINE = 740f

/** Where the drawn name's baseline sits, as a share of its height from the top (to align it with text beside it). */
internal const val WORDMARK_BASELINE_SHARE = WORDMARK_BASELINE / WORDMARK_HEIGHT

/** The name "andvari" as one outline: assets/brand/wordmark.svg's path, verbatim (EB Garamond, outlined, so no font ships). */
internal const val WORDMARK_PATH =
    "M126 14Q101 14 79.5 1.0Q58 -12 44.5 -33.0Q31 -54 31 -77Q31 -111 51.5 -132.5Q72 -154 112 -171L205 -211Q225 -219 229.0 -226.0Q233 -233 234 -253L235 -311Q236 -339 224.0 -356.0Q212 -373 188 -373Q174 -373 160.5 -367.5Q147 -362 139 -355Q135 -351 133.5 -344.5Q132 -338 132 -332Q132 -327 133.0 -319.0Q134 -311 134 -306Q134 -300 118.5 -291.0Q103 -282 84.0 -274.5Q65 -267 51 -267Q44 -267 39.5 -272.0Q35 -277 35 -285Q35 -301 46.0 -317.5Q57 -334 80 -353Q105 -374 135.0 -390.5Q165 -407 194.0 -417.0Q223 -427 245 -427Q293 -427 323.0 -395.0Q353 -363 351 -311L346 -99Q345 -77 354.5 -61.5Q364 -46 378 -46Q399 -46 412 -59Q416 -62 419 -62Q424 -62 427.5 -59.0Q431 -56 431 -51Q431 -39 414 -23Q396 -5 375.5 4.5Q355 14 334 14Q281 14 247 -42H244Q211 -12 183.5 1.0Q156 14 126 14ZM182 -47Q195 -47 204.5 -51.0Q214 -55 221 -64Q225 -68 227.5 -75.0Q230 -82 230 -94L233 -160Q233 -170 230.5 -173.5Q228 -177 223 -177Q221 -177 217.5 -176.0Q214 -175 209 -173Q174 -158 158.0 -141.5Q142 -125 142 -97Q142 -69 155.0 -58.0Q168 -47 182 -47Z M462 3Q454 3 448.0 -0.5Q442 -4 442 -10Q442 -18 448.5 -22.0Q455 -26 465 -29Q480 -34 492.0 -40.5Q504 -47 504 -67V-293Q504 -315 498.0 -331.5Q492 -348 471 -353Q467 -354 464.0 -357.5Q461 -361 461 -369Q461 -383 470 -385Q505 -393 540.5 -406.5Q576 -420 603 -435Q607 -437 611.5 -440.0Q616 -443 619 -443Q624 -443 625.5 -439.5Q627 -436 627 -432Q627 -424 624.5 -405.5Q622 -387 622 -373Q622 -369 622.5 -364.5Q623 -360 624 -359Q659 -391 694.5 -409.0Q730 -427 777 -427Q828 -427 862.5 -388.5Q897 -350 897 -285V-67Q897 -47 909.0 -40.5Q921 -34 936 -29Q944 -26 951.0 -22.0Q958 -18 958 -10Q958 -3 951.5 0.0Q945 3 939 3Q919 3 903.5 1.5Q888 0 873.0 -1.0Q858 -2 840 -2Q823 -2 808.0 -1.0Q793 0 777.0 1.5Q761 3 741 3Q736 3 730.0 0.0Q724 -3 724 -10Q724 -18 730.0 -22.0Q736 -26 744 -29Q759 -34 770.5 -40.5Q782 -47 782 -67V-269Q782 -309 762.5 -331.5Q743 -354 711 -354Q685 -354 665.5 -346.0Q646 -338 627 -324Q623 -321 621.0 -315.5Q619 -310 619 -304V-67Q619 -47 630.5 -40.5Q642 -34 657 -29Q677 -23 677 -10Q677 -4 672.0 -0.5Q667 3 660 3Q640 3 624.5 1.5Q609 0 595.0 -1.0Q581 -2 563 -2Q546 -2 530.5 -1.0Q515 0 498.5 1.5Q482 3 462 3Z M1326 19Q1323 19 1317.5 13.0Q1312 7 1312 4Q1314 -10 1315.5 -25.0Q1317 -40 1318 -51V-57Q1299 -28 1264.0 -7.0Q1229 14 1186 14Q1130 14 1087.0 -14.5Q1044 -43 1019.5 -90.5Q995 -138 995 -194Q995 -259 1024.0 -311.5Q1053 -364 1106.5 -394.5Q1160 -425 1230 -425Q1247 -425 1264.5 -422.5Q1282 -420 1295 -416Q1307 -413 1308 -413Q1313 -413 1313 -429V-554Q1313 -591 1303.0 -606.5Q1293 -622 1271 -626Q1260 -629 1260 -641Q1260 -653 1270 -655Q1309 -664 1344.5 -676.0Q1380 -688 1402 -697Q1413 -702 1417.5 -703.5Q1422 -705 1423 -705Q1433 -705 1433 -694Q1433 -695 1432.0 -683.5Q1431 -672 1429.5 -652.0Q1428 -632 1427 -608L1424 -117Q1424 -83 1429.0 -68.0Q1434 -53 1446 -53Q1451 -53 1458.5 -54.0Q1466 -55 1487 -56Q1502 -57 1502 -46Q1502 -39 1496.0 -31.0Q1490 -23 1485 -23Q1451 -19 1415.0 -10.0Q1379 -1 1343 13Q1336 16 1332.5 17.5Q1329 19 1326 19ZM1233 -50Q1251 -50 1274.0 -59.5Q1297 -69 1312 -85V-296Q1312 -316 1298.0 -336.0Q1284 -356 1261.5 -369.0Q1239 -382 1215 -382Q1191 -382 1168.5 -364.0Q1146 -346 1131.0 -310.5Q1116 -275 1116 -220Q1116 -175 1127.0 -143.0Q1138 -111 1155.5 -90.5Q1173 -70 1193.5 -60.0Q1214 -50 1233 -50Z M1721 21Q1716 21 1709.5 7.5Q1703 -6 1697 -21Q1689 -39 1680.5 -60.5Q1672 -82 1665 -100Q1641 -159 1614.5 -216.0Q1588 -273 1562 -332Q1553 -353 1540.5 -368.0Q1528 -383 1511 -389Q1502 -393 1497.5 -396.5Q1493 -400 1493 -409Q1493 -416 1501.5 -417.5Q1510 -419 1516 -419Q1539 -419 1551.5 -418.0Q1564 -417 1576.0 -415.5Q1588 -414 1608 -414Q1628 -414 1642.5 -415.5Q1657 -417 1673.0 -418.0Q1689 -419 1711 -419Q1717 -419 1725.0 -417.0Q1733 -415 1733 -407Q1733 -399 1726.0 -395.5Q1719 -392 1711 -389Q1700 -385 1694.0 -374.0Q1688 -363 1688 -347Q1688 -338 1688.5 -330.5Q1689 -323 1692 -316L1762 -139Q1763 -139 1763.5 -139.0Q1764 -139 1765 -139L1829 -307Q1832 -316 1833.5 -325.0Q1835 -334 1835 -341Q1835 -360 1828.0 -371.5Q1821 -383 1805 -388Q1795 -392 1789.0 -395.5Q1783 -399 1783 -407Q1783 -414 1790.5 -416.5Q1798 -419 1805 -419Q1827 -418 1842.0 -417.0Q1857 -416 1875 -416Q1892 -416 1905.0 -417.0Q1918 -418 1941 -419Q1949 -419 1956.5 -417.0Q1964 -415 1964 -408Q1964 -395 1944 -388Q1927 -382 1910.5 -365.0Q1894 -348 1885 -324L1807 -130Q1804 -124 1799.0 -112.5Q1794 -101 1789.0 -88.5Q1784 -76 1779.5 -65.5Q1775 -55 1773 -51Q1770 -45 1764.0 -31.0Q1758 -17 1751.5 -2.5Q1745 12 1740 21Z M2056 14Q2031 14 2009.5 1.0Q1988 -12 1974.5 -33.0Q1961 -54 1961 -77Q1961 -111 1981.5 -132.5Q2002 -154 2042 -171L2135 -211Q2155 -219 2159.0 -226.0Q2163 -233 2164 -253L2165 -311Q2166 -339 2154.0 -356.0Q2142 -373 2118 -373Q2104 -373 2090.5 -367.5Q2077 -362 2069 -355Q2065 -351 2063.5 -344.5Q2062 -338 2062 -332Q2062 -327 2063.0 -319.0Q2064 -311 2064 -306Q2064 -300 2048.5 -291.0Q2033 -282 2014.0 -274.5Q1995 -267 1981 -267Q1974 -267 1969.5 -272.0Q1965 -277 1965 -285Q1965 -301 1976.0 -317.5Q1987 -334 2010 -353Q2035 -374 2065.0 -390.5Q2095 -407 2124.0 -417.0Q2153 -427 2175 -427Q2223 -427 2253.0 -395.0Q2283 -363 2281 -311L2276 -99Q2275 -77 2284.5 -61.5Q2294 -46 2308 -46Q2329 -46 2342 -59Q2346 -62 2349 -62Q2354 -62 2357.5 -59.0Q2361 -56 2361 -51Q2361 -39 2344 -23Q2326 -5 2305.5 4.5Q2285 14 2264 14Q2211 14 2177 -42H2174Q2141 -12 2113.5 1.0Q2086 14 2056 14ZM2112 -47Q2125 -47 2134.5 -51.0Q2144 -55 2151 -64Q2155 -68 2157.5 -75.0Q2160 -82 2160 -94L2163 -160Q2163 -170 2160.5 -173.5Q2158 -177 2153 -177Q2151 -177 2147.5 -176.0Q2144 -175 2139 -173Q2104 -158 2088.0 -141.5Q2072 -125 2072 -97Q2072 -69 2085.0 -58.0Q2098 -47 2112 -47Z M2394 3Q2385 3 2379.5 -0.5Q2374 -4 2374 -10Q2374 -18 2380.0 -22.0Q2386 -26 2397 -29Q2418 -36 2426.0 -44.0Q2434 -52 2434 -67V-293Q2434 -316 2428.0 -331.0Q2422 -346 2401 -351Q2397 -353 2393.0 -356.5Q2389 -360 2389 -368Q2389 -381 2400 -384Q2431 -392 2466.5 -405.5Q2502 -419 2527 -431Q2532 -435 2538.0 -438.0Q2544 -441 2548 -441Q2556 -441 2556 -431Q2556 -427 2555.5 -412.5Q2555 -398 2554.0 -381.5Q2553 -365 2553 -353Q2553 -346 2556 -346Q2571 -367 2591.0 -385.5Q2611 -404 2634.0 -416.0Q2657 -428 2680 -428Q2711 -428 2725.0 -416.0Q2739 -404 2739 -385Q2739 -371 2731.5 -354.5Q2724 -338 2712.0 -326.0Q2700 -314 2687 -314Q2678 -314 2669.0 -318.0Q2660 -322 2650 -327Q2641 -331 2631.5 -335.0Q2622 -339 2614 -339Q2589 -339 2569.5 -320.5Q2550 -302 2550 -247V-74Q2550 -56 2562.5 -46.5Q2575 -37 2602 -29Q2613 -26 2618.5 -22.0Q2624 -18 2624 -10Q2624 3 2607 3Q2577 3 2549.0 0.5Q2521 -2 2495 -2Q2478 -2 2462.5 -1.0Q2447 0 2430.5 1.5Q2414 3 2394 3Z M2774 3Q2767 3 2762.0 -0.5Q2757 -4 2757 -10Q2757 -18 2762.5 -22.0Q2768 -26 2776 -28Q2801 -34 2811.5 -41.5Q2822 -49 2822 -66V-282Q2822 -314 2812.0 -330.0Q2802 -346 2778 -350Q2773 -351 2770.0 -355.5Q2767 -360 2767 -366Q2767 -380 2778 -382Q2826 -392 2863.0 -409.5Q2900 -427 2919 -437Q2933 -444 2938 -444Q2949 -444 2949 -434Q2948 -419 2945.0 -394.5Q2942 -370 2939.5 -342.5Q2937 -315 2937 -290V-66Q2937 -52 2947.5 -44.0Q2958 -36 2983 -28Q2991 -26 2997.0 -22.0Q3003 -18 3003 -10Q3003 2 2986 2Q2967 2 2949.0 1.0Q2931 0 2914.0 -1.0Q2897 -2 2879 -2Q2862 -2 2845.0 -1.0Q2828 0 2811.0 1.5Q2794 3 2774 3ZM2876 -499Q2847 -499 2826.0 -520.0Q2805 -541 2805 -570Q2805 -601 2826.0 -621.5Q2847 -642 2876 -642Q2907 -642 2927.5 -621.5Q2948 -601 2948 -570Q2948 -541 2927.5 -520.0Q2907 -499 2876 -499Z"

/** The name as a vector, built once: [WORDMARK_PATH] moved down to its baseline, in the box's own units. */
private val WordmarkVector: ImageVector by lazy {
    ImageVector.Builder(
        name = "Wordmark", defaultWidth = (WORDMARK_WIDTH / 10f).dp, defaultHeight = (WORDMARK_HEIGHT / 10f).dp,
        viewportWidth = WORDMARK_WIDTH, viewportHeight = WORDMARK_HEIGHT,
    ).apply {
        group(translationY = WORDMARK_BASELINE) { addPath(addPathNodes(WORDMARK_PATH), fill = SolidColor(Color.White)) }
    }.build()
}

/**
 * The name "andvari" as one drawing in one color, the theme's text color unless a caller says otherwise. It takes the
 * size of the text it stands in for: its box is 0.98 of [fontSize]'s em. A screen reader reads it as "andvari".
 */
@Composable
internal fun Wordmark(fontSize: TextUnit, color: Color = MaterialTheme.colorScheme.onSurface, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val height = with(density) { (fontSize * 0.98f).toDp() }
    Image(
        rememberVectorPainter(WordmarkVector),
        contentDescription = "andvari",
        colorFilter = ColorFilter.tint(color),
        modifier = modifier.size(width = wordmarkWidth(fontSize, density), height = height),
    )
}

/** The width [Wordmark] takes at [fontSize]: its height, 0.98 of the em, in the drawing's proportion. */
internal fun wordmarkWidth(fontSize: TextUnit, density: Density): Dp =
    with(density) { (fontSize * 0.98f).toDp() } * (WORDMARK_WIDTH / WORDMARK_HEIGHT)

/** ux-error--3 failure feedback — byte-twin of web/extension errors.ts CLIPBOARD_FAILED; kept
 *  desktop-local (not in core's HouseholdCopy — the canon maps errors, not clipboard outcomes).
 *  Pinned by ClipboardGuardTest; edit all three sides together. */
internal const val CLIPBOARD_COPY_FAILED = "Couldn't copy to the clipboard — try again."
