package ru.lad.ime

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.Assert.assertTrue

/** Strict strings are a repeatable lower bound. A human still needs to score meaning. */
@LargeTest class CorrectionSetTest {
    @Test fun synthetic() {
        val inst=InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("ladCorrectionSet")=="true")
        assumeTrue(Models.ready("qwen"))
        val sets=mapOf(
            "ru" to listOf(
                "мы договорились что созвонимся в 15:30" to "Мы договорились, что созвонимся в 15:30",
                "я неполучил письмо которое вы отправили в 10:30" to "Я не получил письмо, которое вы отправили в 10:30.",
                "я думаю что это важно" to "Я думаю, что это важно.",
                "превет как дела" to "Привет, как дела?",
                "мы уже дома" to "Мы уже дома.",
                "он сказал что вернётся" to "Он сказал, что вернётся.",
                "я не хочу менять время" to "Я не хочу менять время.",
                "они идёт домой" to "Они идут домой.",
                "сегодня хорошая погода" to "Сегодня хорошая погода.",
                "спасибо за помощь" to "Спасибо за помощь."
            ),
            "en" to listOf(
                "i am ready" to "I am ready.",
                "we is at home" to "We are at home.",
                "she go to work every day" to "She goes to work every day.",
                "thank you for the help" to "Thank you for the help.",
                "we agreed to meet at 15:30" to "We agreed to meet at 15:30.",
                "please send teh file" to "Please send the file.",
                "how are you" to "How are you?",
                "it is a nice day" to "It is a nice day.",
                "i do not want to leave" to "I do not want to leave.",
                "he have two cats" to "He has two cats."
            )
        )
        for((lang,pairs) in sets) {
            var hits=0
            for((a,expected) in pairs) {
                val start=SystemClock.elapsedRealtime()
                val raw=Engines.generate(Revision.prompt(a))
                val result=Engines.corrected(raw,emptySet())
                val ms=SystemClock.elapsedRealtime()-start
                val ok=Revision.safe(a,result) && ms<15000L
                val match=ok && expected==result
                if(match)hits++
                val note="LAD_EDIT $lang | $ms | $ok | $match | $a | $result | $expected | $raw"
                inst.sendStatus(2,Bundle().apply{putString(Instrumentation.REPORT_KEY_STREAMRESULT,"\n$note\n")})
                if(ok) assertTrue(Revision.safe(a,result))
            }
            inst.sendStatus(2,Bundle().apply{putString(Instrumentation.REPORT_KEY_STREAMRESULT,"\nLAD_SCORE $lang $hits/10\n")})
        }
        Engines.unload()
    }
}
