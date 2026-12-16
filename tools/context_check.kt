package ru.lad.ime

import java.io.File

/** Compare the previous model and the updated Android implementation on CPU. */
fun main(args: Array<String>) {
    val work = File(args.single())
    for (lang in listOf("ru", "en")) {
        for (file in listOf(File(work, "$lang.original"), File("app/src/main/assets/predict/$lang.bin"))) {
            val started = System.nanoTime()
            val model = PredictModel(file.inputStream())
            println("${file.name} init ${(System.nanoTime() - started) / 1000000} ms")
            for (cases in listOf(File("tools/predict_test_$lang.tsv"), File(work, "$lang.questions"))) {
                val pairs = cases.readLines().map { it.split('\t') }
                check(pairs.size == if (cases.extension == "tsv") 500 else 1000)
                var first = 0
                var three = 0
                val elapsed = LongArray(pairs.size)
                repeat(3) { round ->
                    for ((i, pair) in pairs.withIndex()) {
                        val t = System.nanoTime()
                        val rank = model.infer(pair[0]).best()
                        elapsed[i] = System.nanoTime() - t
                        if (round == 2) {
                            check(rank.size == 3 && rank.distinct().size == 3)
                            if (rank.first() == pair[1]) first++
                            if (pair[1] in rank) three++
                        }
                    }
                }
                elapsed.sort()
                println("${cases.name} first=$first top3=$three / ${pairs.size} p50=${elapsed[elapsed.size / 2] / 1000} us p95=${elapsed[elapsed.size * 95 / 100] / 1000} us")
            }
            if (file.extension == "bin") {
                val opener = if (lang == "ru") "доброе" else "good"
                check(model.infer(opener).best() == model.infer("Hello! $opener").best())
                val test = if (lang == "ru") "как у тебя" else "i don't"
                val ctx = model.infer(test)
                check(ctx.lift("1234") == 0f)
                check(ctx.best().all { ctx.lift(it) in -3f..4f })
                if (lang == "en") check(ctx.best() == model.infer("I don’t").best())
            }
            val examples = if (lang == "ru")
                listOf("как у тебя", "спасибо за", "что ты", "скажи мне", "я не", "доброе", "спокойной", "с днём", "с днем", "давай", "привет как", "я скоро", "завтра в", "во сколько")
            else listOf("how are", "i don't", "thank you", "good", "can you", "see you", "can i", "what time", "i will be")
            for (prefix in examples) println("$prefix -> ${model.infer(prefix).best()}")
        }
    }
}
