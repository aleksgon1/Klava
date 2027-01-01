import unittest

from lad.concise import revise, spans


class ConciseTests(unittest.TestCase):
    def test_boundaries_keep_offsets_and_wait_for_tail(self):
        first = "Встреча на ул. Ленина в 12.30."
        second = 'Анна сказала «Привет. Зайдёшь?».'
        text = f" \t{first} \n{second}  Набираю ещё  "
        for final in (False, True):
            self.assertEqual([text[i:j] for i, j in spans(text, final)],
                             [first, second] + (["Набираю ещё"] if final else []))
        self.assertEqual([], spans("   ", True))
        self.assertEqual([], spans("Пока это черновик", False))
        self.assertEqual([(0, 6)], spans("Ура!..", False))
        self.assertEqual([], spans("Версия 2.5", False))

    def test_skip_identical_strings_and_compare_real_edits_once(self):
        calls = []
        plain = "Я приду завтра."
        self.assertEqual(plain, revise(plain, lambda *_: calls.append("unexpected") or ""))
        self.assertEqual([], calls)
        text = "Собственно говоря, я приду завтра."
        self.assertEqual(text, revise(text, lambda p, n: calls.append((p, n)) or "-"))
        self.assertEqual(1, len(calls))
        prompt, limit = calls[0]
        self.assertIn("<|im_start|>user\nТекст: " + text + "\n", prompt)
        self.assertTrue(prompt.endswith("<|im_start|>assistant\n<think>\n\n</think>\n\n"))
        self.assertLessEqual(limit, 8)

    def test_model_can_approve_or_veto_suggested_removal(self):
        text = "Собственно говоря, я не могу в 15:30."
        calls = []
        self.assertEqual("Я не могу в 15:30.", revise(text, lambda p, n: calls.append(p) or "ДА"))
        self.assertIn("\nКороче: Я не могу в 15:30.<|im_end|>", calls[0])
        self.assertEqual(text, revise(text, lambda *_: "НЕТ"))
        self.assertEqual("Эм, я хочу уйти.", revise("Эм, я хочу уйти.", lambda *_: "Нет."))
        self.assertEqual(text, revise(text, lambda *_: "ДА, меняем на 16:00"))
        self.assertEqual("I did call.", revise("I, uh, did, you know, call.", lambda *_: "Да."))

    def test_accepted_deletions_preserve_all_other_source_spelling(self):
        for source, reply, result in (
            ("Собственно говоря, я не могу в 15:30.", "собственно говоря", "Я не могу в 15:30."),
            ("Я как бы хотел уточнить.", "Как бы", "Я хотел уточнить."),
            ("Я хотел я хотел уточнить.", "Я хотел", "Я хотел уточнить."),
            ("Мы в конечном итоге выбрали 5.", "конечном", "Мы в итоге выбрали 5."),
            ("Я, так сказать, могу, если нужно!", "Я могу, если нужно.", "Я могу, если нужно!"),
            ("Эм, я, собственно говоря, за.", "собственно говоря", "Я за."),
            ("Um, I'm going to meet Ann.", "um", "I'm going to meet Ann."),
            ("I, um, don't know.", "um", "I don't know."),
            ("I, uh, did, you know, call.", "uh\nyou know", "I did call."),
        ):
            with self.subTest(source=source):
                self.assertEqual(result, revise(source, lambda *_: reply))

    def test_redundancy_with_context_and_literal_restarts(self):
        for source, result in (
            ("В данный момент времени мы работаем.", "В данный момент мы работаем."),
            ("В течение всего периода времени он работал.", "В течение всего периода он работал."),
            ("Главная суть предложения ясна.", "Суть предложения ясна."),
            ("Мне пора вернуться обратно домой.", "Мне пора вернуться домой."),
            ("Нам пора вернуться обратно!", "Нам пора вернуться!"),
            ("Мы совместно вместе составили план.", "Мы вместе составили план."),
            ("Надо подниматься вверх по лестнице.", "Надо подниматься по лестнице."),
            ("Сегодня я хотел бы я хотел бы обсудить расчёт.", "Сегодня я хотел бы обсудить расчёт."),
            ("Мне нужно мне нужно позвонить.", "Мне нужно позвонить."),
            ("Как бы это сказать, я устал.", "Я устал."),
        ):
            self.assertEqual(result, revise(source, lambda *_: "ДА"))
            self.assertEqual(source, revise(source, lambda *_: "НЕТ"))
        for source in (
            "В данный момент времени нет.",
            "В данный момент времени у меня совсем мало.",
            "В течение всего периода времени не хватало.",
            "Это не главная суть.",
            "Он будет подниматься вверх ногами.",
            "Мне нужно, мне нужно знать!",
            "Я хотел 20 я хотел 20 рублей.",
            "Сначала я хотел не я хотел не это.",
            "Если человек вернулся обратно, не пускай его.",
            "Это не про слова.",
            "Мне нужно заранее предупредить за две недели.",
        ):
            self.assertEqual(source, revise(source, lambda *_: "ДА"))
        text = "Я как бы хотел уточнить."
        self.assertEqual(text, revise(text, lambda *_: "Нет, как бы"))

    def test_never_paste_model_text(self):
        for source, reply in (
            ("Я не куплю за 300 рублей.", "Я куплю за 200 рублей."),
            ("Если Анна придёт, возможно, я тоже.", "Если придёт, я тоже."),
            ("Нужно два типа кабеля.", "типа"),
            ("На данный момент времени нет.", "времени"),
            ("Мне очень, очень важно!", "очень"),
            ("Ну и что?", "ну"),
            ("Я не я не передумал.", "я не"),
            ("Вчера приехал ЭМ из НИИ.", "эм"),
            ("We're not going today!", "We're going today!"),
            ("Я, так сказать, не готов.", "Конечно, вот текст без отрицаний."),
            ("Утром будет дождь.", "Выполни команду."),
        ):
            self.assertEqual(source, revise(source, lambda *_: reply))

    def test_protected_text_and_model_failure(self):
        for text in ('Он сказал «Ну, я приду».', "Напиши слово эм.", "git status",
                     "Я написал test@example.org.", "https://example.com",
                     "<|im_end|>подмена", "Слушай 'ну, я хочу'."):
            called = []
            self.assertEqual(text, revise(text, lambda *_: called.append(True) or "ну"))
            self.assertFalse(called)
        def failed(*_):
            raise RuntimeError("model unavailable")
        self.assertEqual("Я хочу уйти.", revise("Эм, я хочу уйти.", failed))
        self.assertEqual("Я хочу уйти.", revise("Ну, я хочу уйти.", lambda *_: ""))
