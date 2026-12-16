package ru.lad.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.lang.ref.Reference
import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Fixed probes for swipe vocabulary changes, selected without a dictionary lookup.
 * Do not mine these examples for training or use them to construct the lexicon.
 * The last word is the only target. No transcript or user history is involved.
 */
class SwipeCoverageTest {
    private val assets = if (File("src/main/assets").isDirectory) File("src/main/assets")
                         else File("app/src/main/assets")

    private fun predictor(neural: Boolean) = Predict { path ->
        // The language model receives the same context in both runs. This switch
        // disables only the small, language-independent gesture ranker.
        if (!neural && path == "predict/swipe.bin") throw FileNotFoundException(path)
        File(assets, path).inputStream()
    }

    private data class Sample(val context: String, val word: String)

    private fun phrases(text: String) = text.trim().lines().flatMap { line ->
        line.split(',').map {
            val phrase = it.trim()
            Sample(phrase.substringBeforeLast(' ') + " ", phrase.substringAfterLast(' '))
        }
    }.also { cases ->
        assertEquals(80, cases.size)
        assertEquals(80, cases.distinctBy { it.word }.size)
        assertTrue(cases.all { it.context.isNotBlank() && it.word.length in 2..24 && it.word.toSet().size >= 2 })
    }

    private val commonRu = phrases("""
        скажи да, ответ нет, ну как, прямо тут, кто там
        сам знаю, ты где, это мой, он был, ещё раз
        через час, очень жду, всё уже, можно мне, это тебе
        если что, а когда, ты дома, вижу нас, и тебя
        очень рад, мой друг, на ночь, добрый день, так было
        там есть, в этот, или так, тут все, у меня
        будет время, есть дело, я скоро, ну ладно, я сейчас
        тогда давай, тебе тоже, я могу, прямо здесь, первый год
        мне нужно, всё равно, не хочу, что дальше, ещё один
        большое спасибо, всем привет, до завтра, а потом, да хорошо
        приду позже, там будет, на работу, да конечно, очень приятно
        напиши вечером, ты сегодня, уже можно, нам надо, просто скажи
        пришли адрес, на самом деле, и больше, всем пока, скоро буду
        мой телефон, я просто, очень люблю, уже почти, скажи почему
        не очень, последний вопрос, это правда, давай вместе, меня ждут
        всё понятно, это важно, добрый вечер, я думаю, спасибо большое
    """)

    private val commonEn = phrases("""
        thank you, talk to me, not yet, come in, he is
        see it, take my, lights on, and we, I am
        give up, do not, tell us, say yes, why now
        are they, over there, right here, where did, what time
        coming home, so good, take care, go back, by then
        on my way, a new, I like, did she, if that
        it was, very well, days ago, can get, head out
        for him, and her, as far, will do, more than
        good day, no more, let me know, how much, what about
        would love, just want, go ahead, please send, many people
        all right, good morning, see you tomorrow, working late, my phone
        can wait, let them, this week, I think, not sure
        tell everyone, would be, say hello, first thing, my friend
        sounds great, next year, have fun, to work, a little
        no thanks, the other, I understand, coming today, never mind
        talk later, very nice, help please, always happy, same place
    """)

    private val formsRu = phrases("""
        у соседей, к друзьям, между окнами, со стульями, на стенах
        за деревьями, для дочерей, возле подъездов, в очередях, к родителям
        без ключей, у врачей, на вокзалах, перед дверями, из коробок
        по выходным, в городах, пачку салфеток, между этажами, за рулём
        с батарейками, рядом с остановкой, к понедельнику, много фотографий, на каникулах
        с уведомлениями, в приложениях, перед переговорами, по расписанию, без наушников
        новых сотрудников, на совещаниях, у покупателей, в командировке, перед тренировкой
        около поликлиники, на перекрёстке, около общежития, пара ботинок, с преподавателями
        уже договорились, когда созвонимся, пожалуйста напишите, обязательно перезвоню, сейчас выезжаем
        пока собираемся, не торопитесь, подожди закончу, документы подписали, чуть задерживаюсь
        быстро доберёшься, раньше приезжали, потом увидимся, по дороге заеду, если получится
        давай перенесём, обязательно проверьте, уже оплачено, она проснулась, они вернутся
        файлы сохранились, когда освободишься, как разберёмся, вы подтверждаете, можно переслать
        они смеются, книги прочитаны, это обсуждалось, будут проверять, завтра заберёте
        к ближайшей, у знакомых, за последними, вместе с младшими, в соседнем
        будем осторожнее, для начинающих, возле открытого, немного потеплее, в следующем
    """)

    private val formsEn = phrases("""
        three children, sore feet, sharp teeth, wild geese, field mice
        happy families, wooden shelves, fallen leaves, old watches, city buses
        several choices, new companies, large boxes, two sandwiches, tough decisions
        important messages, five opportunities, partial refunds, recent deliveries, travel expenses
        open windows, other countries, big cities, mixed feelings, legal documents
        different approaches, weekly meetings, detailed instructions, free tickets, customer reviews
        already written, never forgotten, we went, they brought, just finished
        been working, you promised, finally arrived, it happened, just wondering
        she teaches, items missing, he tries, they agreed, just received
        been waiting, invoice paid, she thought, someone called, kids playing
        got married, you mentioned, still running, order shipped, plans changed
        needs fixing, I noticed, spent travelling, been studying, keeps losing
        they misunderstood, meeting postponed, nothing scheduled, we negotiated, recently cancelled
        she appreciates, recently updated, password protected, items purchased, still recovering
        feeling better, much worse, got busier, seems easier, move faster
        the funniest, a quieter, looks brighter, gets colder, the cheapest
    """)

    private val casualRu = phrases("""
        ну окей, я щас, мне норм, это жесть, просто кайф
        давай го, это жиза, ну капец, вообще топ, ну блин
        лови мем, полный кринж, хороший вайб, это рофл, ну лол
        вот прикол, тот чел, какой трэш, всем ку, ну плиз
        огромное спс, дай пруф, зацени фотку, напиши в директ, скинь видос
        мне пофиг, ну сорян, там движ, без напряга, вообще огонь
        это зашквар, решили чилить, я залип, это имба, тот челлендж
        на созвоне, скинь ссылку, отправь скрин, в личку, через мессенджер
        новый чатик, оставь коммент, в телеге, прослушай голосовуху, глянь сторис
        есть инет, включи вайфай, кинь геолокацию, открой браузер, нужен ноут
        поставь лайк, новый пост, закинь фотки, пришли стикер, без спама
        общий чат, нужно отписаться, посмотри стрим, загрузи аватарку, перешли гифку
        поймал баг, допилим фичу, после апдейта, жду релиз, нашли косяк
        новый дедлайн, после митинга, нужен фидбек, срочно задеплоить, проверь коммит
        на проде, сохраняй бэкап, разбери тикеты, после ребута, открывай репозиторий
        сломался роутер, это фейк, бери павербанк, где зарядка, работает офлайн
    """)

    private val casualEn = phrases("""
        hey bro, just chill, pretty cool, so cringe, that vibe
        no cap, for real, sounds legit, too sus, kinda weird
        my bad, thanks dude, say hi, big yikes, good vibes
        is this spam, so hyped, pure chaos, this slaps, feels awkward
        oh wow, I gotta, you wanna, they gonna, just lemme
        never mind lol, that meme, love ya, totally awesome, so relatable
        hey bestie, just kidding, sounds dope, whatever rn, text me asap
        on mute, group chat, send pics, drop a selfie, going viral
        check inbox, hit subscribe, your username, send screenshot, post online
        new hashtag, funny memes, add emoji, new follower, started streaming
        just scrolling, a podcast, another notification, still buffering, please unsubscribe
        share playlist, not clickable, send attachment, save offline, posted yesterday
        latest update, push notifications, restart router, bad wifi, low battery
        quick sync, need feedback, project deadline, next sprint, open ticket
        please debug, run tests, code review, merge conflict, ready to deploy
        the backend, nice frontend, push commits, take backup, still downloading
    """)

    private data class Vec(val x: Float, val y: Float) {
        fun to(q: Vec, t: Float) = Vec(x + (q.x - x) * t, y + (q.y - y) * t)
        fun distance(q: Vec) = hypot(x - q.x, y - q.y)
    }

    private class Board(val ru: Boolean, split: Boolean) {
        private val config = KeysConfig(ru = ru, mode = if (split) "split" else "normal")
        private val rows = KeysLayout.rows(config, 0)
        private val width = if (split) 768f else 392f
        private val zones = KeysLayout.zones(config, rows, width, rows.size * config.rowDp.toFloat(), 1f)
        private val letters = zones.filter { it.key.letter }
        private val copies = letters.groupBy { it.key.value.single().lowercaseChar() }
        val geometry = KeysSwipeGeometry(zones)
        private val unit = geometry.unit

        /** Rounded corners, variable speed, noisy aim and a small uniform drift. */
        fun stroke(word: String, seed: Long): List<TracePoint> {
            val rng = Random(seed * 7919L)
            fun noise() = rng.nextGaussian().toFloat().coerceIn(-2f, 2f)
            val dx = noise() * .10f
            val dy = noise() * .11f
            val hz = intArrayOf(60, 90, 120)[rng.nextInt(3)]
            var lastX = if (rng.nextBoolean()) width else 0f
            val path = word.map { raw ->
                val ch = if (raw == 'ё' && seed % 2L == 0L) 'е' else raw
                val key = copies.getValue(ch).minBy { abs(it.x - lastX) }
                lastX = key.x
                Vec((key.x + (dx + .20f * noise()) * key.width) / unit,
                    (key.y + (dy + .16f * noise()) * key.height) / unit)
            }
            val trace = ArrayList<TracePoint>()
            var elapsed = 0f
            var next = 0f
            fun draw(a: Vec, b: Vec, control: Vec = a.to(b, .5f)) {
                val length = a.distance(control) + control.distance(b)
                val duration = (10f + 12f * length) * (.82f + .46f * rng.nextFloat())
                while (next < elapsed + duration) {
                    val t = (next - elapsed) / duration
                    val point = a.to(control, t).to(control.to(b, t), t)
                    trace += TracePoint(point.x + noise() * .016f, point.y + noise() * .016f, next.roundToLong())
                    next += 1000f / hz
                }
                elapsed += duration
            }
            var from = path.first()
            for (i in 1 until path.lastIndex) {
                val p = path[i]
                val cut = .55f + .85f * rng.nextFloat()
                fun trim(other: Vec) = p.to(other, min(.43f, cut / p.distance(other).coerceAtLeast(.01f)))
                val enter = trim(path[i - 1])
                val exit = trim(path[i + 1])
                draw(from, enter)
                draw(enter, exit, p)
                from = exit
            }
            draw(from, path.last())
            trace += TracePoint(path.last().x, path.last().y, elapsed.roundToLong())
            return trace
        }

        fun claimed(points: List<TracePoint>): Boolean {
            val x = points.first().x * unit
            val y = points.first().y * unit
            val down = letters.firstOrNull { it.contains(x, y) } ?: return false
            val motion = KeysMotion(config, down, x, y, 1f, 8f)
            for (point in points.drop(1)) motion.move(point.x * unit, point.y * unit)
            return motion.phase == KeysMotion.Phase.SWIPE
        }
    }

    private class Counts {
        var n = 0
        var first = 0
        var three = 0
        fun record(word: String, choices: List<String>) {
            n++
            if (choices.firstOrNull() == word) first++
            if (word in choices) three++
        }
        override fun toString() = "$first/$three/$n"
    }

    private fun usedHeap(): Long {
        val vm = Runtime.getRuntime()
        vm.gc()
        return vm.totalMemory() - vm.freeMemory()
    }

    private fun millis(nanos: Long) = String.format(Locale.ROOT, "%.2f", nanos / 1e6)
    private fun sizeMib(bytes: Long) = String.format(Locale.ROOT, "%.2f", bytes / 1048576.0)

    private fun evaluate(neural: Boolean, full: Boolean) {
        // Mapped files can stay off-heap. Report their mapped capacity separately;
        // neither figure measures Android resident memory or foreground latency.
        val indexSize = listOf("ru", "en").sumOf { File(assets, "predict/$it.klx").length() }
        val initial = if (full) usedHeap() else 0L
        val start = System.nanoTime()
        val predict = predictor(neural)
        val init = System.nanoTime() - start
        val kind = if (neural) "net" else "geometry"
        if (full) {
            val retained = usedHeap() - initial
            println("model=$kind initMs=${millis(init)} approxJvmHeapMiB=${sizeMib(retained)} " +
                "indexMiB=${sizeMib(indexSize)}")
        }
        val misses = System.getenv("LAD_SWIPE_MISSES") == "1"
        for (ru in listOf(true, false)) {
            val lang = if (ru) "ru" else "en"
            val common = if (ru) commonRu else commonEn
            val groups = linkedMapOf(
                "common" to common,
                "forms" to if (ru) formsRu else formsEn,
                "casual" to if (ru) casualRu else casualEn
            )
            val single = Board(ru, false)
            val split = Board(ru, true)
            val times = ArrayList<Long>()
            val total = Counts()
            var fingerprint = 1
            if (full) {
                // Prime model and JIT with gestures distinct from the scored trials.
                for (sample in common.take(24)) {
                    val points = single.stroke(sample.word, 71031L + sample.word.hashCode())
                    predict.swipe(points, single.geometry.centers(points), sample.context, ru, emptyMap(), "normal")
                }
            }
            for ((group, samples) in groups) {
                val hits = Counts()
                val short = Counts()
                val long = Counts()
                var unclaimed = 0
                for ((index, sample) in samples.withIndex()) {
                    if (!full && index % 10 != (index / 10) % 2) continue
                    val board = if (index % 2 == 0) single else split
                    val points = board.stroke(sample.word, 40113L + sample.word.hashCode())
                    fingerprint = 31 * fingerprint + (31 * sample.hashCode() + points.hashCode())
                    val choices = if (!board.claimed(points)) {
                        unclaimed++
                        emptyList()
                    } else {
                        val map = board.geometry.centers(points)
                        val tick = System.nanoTime()
                        val raw = predict.swipe(points, map, sample.context, ru, emptyMap(), "normal")
                        times.add(System.nanoTime() - tick)
                        raw.map { it.lowercase() }
                    }
                    assertTrue(choices.size <= 3 && choices.distinct().size == choices.size)
                    hits.record(sample.word, choices)
                    total.record(sample.word, choices)
                    (if (sample.word.length <= 5) short else long).record(sample.word, choices)
                    if (misses && sample.word !in choices) println("miss $lang $group ${sample.word} $choices")
                }
                assertEquals(if (full) 80 else 8, hits.n)
                if (group == "common") {
                    assertTrue("Too many missed common words: $lang $hits", hits.three >= hits.n / 2)
                }
                println("swipe $kind $lang $group top1/top3/n=$hits short=$short long=$long unclaimed=$unclaimed")
            }
            if (full) {
                times.sort()
                fun percentile(p: Double) = millis(times[ceil(times.size * p).toInt() - 1])
                println("total $kind $lang top1/top3/n=$total samples=$fingerprint " +
                    "calls=${times.size} p50Ms=${percentile(.50)} p95Ms=${percentile(.95)}")
            }
        }
        Reference.reachabilityFence(predict)
    }

    @Test fun vocabularyAndSwipeRanker() {
        // Keep routine builds short. For all 480 targets and the paired ablation,
        // export LAD_SWIPE_BENCH=1 before starting the JVM or Gradle test task.
        val full = System.getenv("LAD_SWIPE_BENCH") == "1"
        evaluate(true, full)
        if (full) evaluate(false, true)
    }
}
