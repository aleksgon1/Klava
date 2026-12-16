"""Original short conversational lists and regular endings for swipe input.

Supplemental weights are ranking hints, not observed counts. No user dictionary
or keyboard log is used. All roots below are public/common vocabulary.
"""

def russian(put):
    put("""
        ага угу неа неее нееет дааа нее ого офигеть офигенно фигасе нифига ничоси
        капец жесть жёстко блин блинский пипец ппц пзц фигня хрень ерунда лажа
        бред жиза имба ор ору угар угараю ржу ржач лол кек ахах ахаха ахахах хаха
        хахаха хех хм хмм мда ну-ну да-да ой-ой ого-го ой упс уф эх ну-ка
        обалдеть обалденно балдёж бомба огонь топ топчик зачёт пушка норм нормас
        нормуль нормалды нормалёк окей ок окейно окейчик океюшки оки
        забей забили забейте кайф кайфую кайфово крутяк годно годнота прикол
        прикольно клёво суперски тупо мутно странновато вау чётко шикарно шик
        жесть-то треш трэш эпик фейл фейспалм шок шокирован шокирована
        пасиб спасиб спс спасибки пасиба плиз пж пжл пжлст плз сорри сорян сори
        спасибочки прости извини извиняюсь извинился безобидно
        прив приветик приветики приветы здарова здаров здорово здорова дарова
        здоровки приветствую хай хеллоу хей йоу салют ку ку-ку покедова покасики
        пока-пока поки увидимся спишемся услышимся созвонимся спокойной споки
        добренько доброе утречко вечерочек приятненько удачки взаимно обнял обняла
        жду ждууу скучаю скучашки люблю любимка солнышко зая зай котик лапуль
        чел челик бро братан братуха брателло дружище дружбан подруга подружка
        кореш мужик чувак чуваки пацаны ребят ребятки девчонки народ ребзя
        токсик краш кринж кринжово кринжатина кринжую кринжанул кринжанула
        вайб вайбово вайбик хайп хайпово хайпанул чилл чил чиллим чилю чилим
        чиллить чилить залип залипла залипли залипнуть залипаю зависаю зависли
        туса тусим тусить движа движ движуха вписка вечеринка заруба мемас мемасы
        рофл рофлишь угараешь угарает рофлю рофлим рофлить рофлан рофлил рофлили
        пруф пруфы пруфов пруфами флекс флексить флексишь хейт хейтер хейтеры
        скам скип скилл шарю шаришь шарит шарим шарят изи го погнали погнали-ка
        вкатиться впадлу влом лень походу короче короч кста кст
        щас сейчас ща щасик секунду сек секу мин минуточку минутку погодь погоди
        чо чё че чёт чё-то че-то шо шо-то ничё ничо
        ваще вообще вообще-то хз ззз лан ладн ладушки давай
        давайки давай-ка крч чз типа тока ток прям прям-таки
        канеш разумеется само собой наверн наверное кароч
        мб сёдня седня сёдни сёня завтра послезавтра
        встретимся подскочу подъеду подъезжаю подъехал подъехала выезжаю выехал
        заеду заберу доехал доехала добралась добрался наберу отзвонюсь отпишусь
        перезвоню набери позвони напомни напишу пишу отвечу ответа завал
        занята занят попозже пораньше ща-ща чуть-чуть погодка
        добежал побежал ушёл дошёл пришёл зашёл зашла подождём доберёмся
        скинь скиньте кинь киньте пришли перешли отправь отправьте глянь гляну
        зацени заценил зацените чекни чекну чекнем шарни расшарь закинь закину
        закачу залей залил видос видосик кружок голосовуха голосовое голосовые
        личка личку личке лички личкой лс лк дм директ директе инет инета инете
        телега телегу телеге телеги телегой телеграм телеграмм телеграме телеграмме
        телеграма телеграмма телеграмчик тг ватсап вацап вотсап ватсапе вотсапе
        дискорд дискорде скайп зум зуме вк вконте вконтакте инста инсту инсте
        инстаграм инстаграме ютуб ютубе ютуба ютубчик тикток тиктоке тиктока
        ютюб ютюбе сторис сториз рилс рилсы стрим стори рил репост кешбэк кэшбэк
        пдф пдфку вайфай вайфая вайфае вай-фай блютуз блютус андроид айос айфон
        винда винду винды винде виндой линукс линуксе гугл гугле гуглить загугли
        яндекс яндексе озон озоне маркетплейс маркетплейсы маркетплейсе вб пвз
        озвучка озвучки капча капчу спам спама спаме спамить фидбек фидбэк оффер
        релиз прод проде продакшен продакшене продакшн тест тесте тестить тестишь пофикси
        пофиксю фиксанул фиксанула аппрув аппрувнуть созвон дедлайн
        горит аврал блокер синк затык апнуть откатить выкатить раскатить
        исполняшка подрубить подключить выключи отключи включи залогиниться
        крашится вылетает вылетело лаги тормозит подлагивает подтупливает сломалось
        глючит глюканул зависло зависает тупит тупит-то тупняк пашет заработало
        перезагрузи перезапусти ребутни обнови обновился обновилась обновилось
        пинг пингани отпингую удалёнка удалёнке отпишись лови держи допилим
        жопа жопе задолбало задолбался задолбалась достало бесит нафига нахрена
        похоже пох пофиг пофигу хрен хреново охренеть офигел офигела охренел
        бля блядь бл пиздец пизда пиздато пиздос пздц
        сука суки суку нахуй нахуя нахер нахрен фиг знает хуй хуйня хуйню херня
        херню хернёй херни хреновина ёпт ё-моё ёб твою ёлки ебать ёбнутый
        заебало заебался заебалась заебали заебись збс охуеть охуенно охуел охуела
        похуй пофигист срать обосраться зашибись нихуя нихрена нах нафиг
        прикалываешься прикинь кайфанул кайфанула зашло заходит угарно угораю
        жизненно мощно имхо зашквар зашкварно троллишь чиллю чиллишь чиллит
        чиллят чилишь рофлила скидывай скидывайте видосы голосовуху прикрепи
        перешлите отписался отписалась созвонились созвониться наберёшь напишешь
        ответишь скинешь перезвонишь заедешь заедем подвезёшь подъедешь подъедем
        подъехали доеду опаздываю успеваю задерживаюсь освободишься освободился
        освободилась договорились встречаемся разбираюсь отпишемся посидим потусим
        погуляем заскочу выезжаем забежим загляну заглянем отвисло отвалилось
        вылетела вылетают прогрузилось подгружается фризит тормознуло тормозят
        лагает лагают залогинился залогинилась разлогинило разлогиниться запушил
        запушила задеплоил задеплоила откатил откатила откатили закинул закинула
        расшарил расшарила расшарить расшарю расшаришь заливай выложи скачай
        перезайди отсканируй сгенерируй скопируй
    """, 680)
    # Hard masculine nouns. Sibilant stems have different endings.
    for w in """
        видос видосик мем мемчик мемасик лайк дизлайк репост коммент пост чат чатик
        стикер стикерпак аватар аватарчик ник никнейм линк скрин скриншот пруф
        подкаст аккаунт акк клик фотосет ролик смайл спойлер инсайд вайб трек
        созвон виджет баг багфикс фикс лог бэкап бекап коммит конфиг
        апдейт билд релиз деплой дедлайн мит митинг дейлик таск тикет проект
        спринт фреймворк макет прототип бриф лонгрид промпт промт токен
        чатбот бот датасет тег хештег хэштег стрим донат клип шортс ретвит
        мод модем геймпад чит скилл скил скин лут квест рейд раунд ранг
        комп ноут гаджет девайс смартфон телек планшет смарт айфон пауэрбанк
        пин пин-код браузер мессенджер маркетплейс самокат велик картофан
        перекус перекур рофл прикол косяк трюк
        скринкаст плейлист рилс гайд туториал мемас анонс шорткат лайфхак рингтон
        трекер коворкинг фидбэк кешбэк кэшбэк бонус постамат самовывоз контент
        аутсорс воркшоп митап вебинар подкастер деморолик саундтрек
    """.split():
        put(" ".join(w+end for end in ("", "а", "у", "е", "ом", "ов", "ам", "ами", "ах")), 195)
        put(w+("и" if w[-1] in "кгхшщчж" else "ы"), 265)
    for w in ("пуш", "патч", "челлендж", "кринж", "мерч", "краш", "скетч"):
        put(" ".join(w + e for e in ("", "а", "у", "е", "ем", "ей", "ам", "ами", "ах")), 195)
        put(w + "и", 265)
    for w in ("реплей", "хоткей", "дисплей"):
        root = w[:-1]
        put(" ".join(root + e for e in ("й", "я", "ю", "е", "ем", "и", "ев", "ям", "ями", "ях")), 195)
    for w in """
        фотка аватарка личка ссылочка голосовушка голосовуха гифка фоточка картинка
        переписка тусовка тусовочка флешка симка мобилка трубка зарядка подписка
        учётка удалёнка заявка заявочка задачка таска прога приложуха
        обновка ветка прошивка настройка раскладка кнопка клавиатурка
        фишка штука железка посылка доставка кружка встречка видюшка
        видяшка залипалка нейронка аватарочка гифочка
    """.split():
        root = w[:-1]
        put(" ".join(root+end for end in ("а", "у", "е", "ой", "ам", "ами", "ах")), 195)
        put(root+("и" if root[-1] in "кгхшщчж" else "ы"), 245)
    put("""
        фича фичу фичи фиче фичей фич фичам фичами фичах
        фоток аватарок личек ссылочек голосовушек голосовух гифок фоточек
        картинок переписок тусовок тусовочек флешек симок мобилок трубок
        зарядок подписок учёток удалёнок заявок заявочек задачек тасок прог
        приложух обновок веток прошивок настроек раскладок кнопок клавиатурок
        фишек штук железок посылок доставок кружек встречек видюшек видяшек
        залипалок нейронок аватарочек гифочек
        нейросеть нейросети нейросетей нейросетью нейросетям нейросетями нейросетях
    """, 195)
    for w in """
        лайкнуть скинуть перекинуть кинуть закинуть подкинуть выкинуть прикинуть
        накинуть прокинуть глянуть кликнуть чекнуть свайпнуть тапнуть тыкнуть
        пушнуть пингануть багнуть лагнуть дропнуть скипнуть фоткнуть кринжануть
        хайпануть апнуть репостнуть реплайнуть тегнуть спамнуть линкануть
        шернуть шарнуть скипануть стартануть фиксануть ливнуть апдейтнуть зумнуть
        кикнуть смахнуть пролистнуть дизлайкнуть мотнуть листнуть
    """.split():
        stem = w[:-3]
        if w in {"скинуть", "перекинуть", "кинуть", "закинуть", "подкинуть",
                 "выкинуть", "прикинуть", "накинуть", "прокинуть", "глянуть"}:
            imperative = ("ь", "ьте")
        else:
            imperative = ("и", "ите")
        personal = ("ёшь", "ёт", "ём", "ёте") if w.endswith("ануть") or w in {
            "мотнуть", "смахнуть", "листнуть", "пролистнуть"
        } else ("ешь", "ет", "ем", "ете")
        endings = ("уть", "у", *personal, "ут", *imperative, "ул", "ула", "ули", "уло")
        put(" ".join(stem + e for e in endings), 265)
    for w in ("банить", "забанить", "разбанить", "троллить", "спамить", "стримить",
              "застримить", "гуглить", "загуглить", "рофлить", "донатить"):
        stem = w[:-3]
        first = {"спамить": "спамлю", "стримить": "стримлю", "застримить": "застримлю",
                 "донатить": "доначу"}.get(w, stem + "ю")
        put(first, 265)
        put(" ".join(stem + e for e in ("ить", "ишь", "ит", "им", "ите", "ят",
                                         "ил", "ила", "ило", "или")), 265)
    for stem in """
        айтишн кринжов кайфов топов лампов хайпов чатов
        токсичн вайбов рофельн забавн офигенн обалденн клёв классн адекватн
        неадекватн прикольн годн багованн мемн вирусн трендов зашкварн
    """.split():
        put(" ".join(stem+e for e in ("ая","ое","ого","ой","ую","ому","ом","ым","ых","ыми","ые")), 110)
        put(stem+"ый", 155)


def english(put):
    put("""
        gonna wanna gotta kinda sorta dunno lemme gimme tryna finna imma yall
        ain't ain'tcha bruh bro bros dude dudes unfollows rizzy
        hey heya yo yup yep yupp nope nah naah yeah ya yay yesss yikes whoa woah
        jeez gee gosh dang dangit oops oof ouch ugh mhm hmm haha hahah hahaha
        hehe heh hah lol lmao lmfao rofl roflmao omg omfg wtf wth smh tbh tbf ngl
        btw idk idc imo imho iirc iow fyi irl afaik asap atm afk brb bbl bbs ttyl
        thx thanx tysm ty np nvm pls plz rn ikr fr frfr jk jkjk dm dms pm gtg fomo
        hmu ily tn wyd wya bff bestie besties bae boo fam pal mate sis chill chiller
        chillin chilling vibing vibe vibes viber comfy cringe cringey sus sussy
        salty legit mid dope rad lit sick slay flex lowkey highkey hype hyped
        fire af rip based savage flexing mood goals epic win fail fails meme memes
        memeable viral relatable lolz lols dank iconic wholesome delulu simp simping
        yeet yeeted yapping yap yapped slaps slayed rizz rizzed cap noob noobs
        troll trolling trolls shade stan stans ghosting ghosted catfish catfished
        hangout catchup meetup meetups coffee run errands groceries pizza snacks
        snacky brunch takeout takeaway delivery takeaways catchya cya laters
        wassup sup whatcha whaddya whatevs whatever wut prolly probs chillax
        dropoff pickup pickups tonight tomorrow tonite nm msg msgs msged
        message messages messaging texted texting texts pinged pinging pings
        replied replies replying reply resend sent forwarding forwarded notifications
        screenshots screenshot screenshotting
        emoji emojis gif gifs reels reel stories livestream livestreams livestreaming
        youtube youtuber tiktok instagram insta facebook whatsapp telegram reddit
        twitter discord gmail zoom skype facetime snapchat slack twitch github gitlab
        selfie selfies hashtag hashtags vlog vlogs vlogger vloggers podcast podcasts
        spotify netflix binging binged streaming streamed unsubscribed subscribed
        follower followers unfollow unfollowed unfollowing block blocked blocking
        unblock unblocked muting unmute muted archived pinned unpinned reposts
        retweet retweeted screenshotter uploads uploaded uploading
        login logins signup signups logout backup backups reboot rebooting rebooted
        deploy deployed deploying deployment deployments repo repos backend frontend
        workflow workflows bugfix bugfixes refactor refactored refactoring hotfix
        commit commits committed committing pushed pushing pull merge merged merging
        rollback debugging debugger debugged coding dev devs coder coders devops
        runtime docker kubernetes javascript typescript python linux android iphone
        ios macos ipad laptop tablet earbuds bluetooth wifi hotspot mobile smartphone
        keyboard keyboards swipe swiped swiping swipes autocorrect autocorrected
        predictions dictionary dictionaries speech voiceover chatbot chatbots
        chatgpt openai claude gpt llm llms prompt prompts token tokens dataset datasets
        todo bug bugs buggy glitch glitches lag lagging lagged laggy crashing crashed
        crashes freeze freezes frozen updates updating updated reinstall reinstalled
        syncing synced syncs scheduled rescheduled scheduling calendar invite invites
        onboarding wfh remote coworker coworkers teammate teammates standup standups
        meetings followup feedback brainstorm brainstorming timeline
        workload deadline deadlines sprint sprints tasks backlog ticket tickets
        gamer gamers gaming multiplayer matchmaking queue queued respawn headshot
        buddies clutch carried carry loot nerf nerfed buff buffed gg ggwp ez wp
        npc npcs pvp pve fps rpg mmo streamer streamers online offline timeout
        badass crap damn dammit bloody hell fuck fucking fucked shit
        bullshit shitty sucks dumbass asshole pissed freaking frickin
        tho bc cuz cos ik idm
        tldr tgif ofc ttyt gtfo icymi tmr tmrw nbd lmk
        hbu wbu wdym omw bday squad squads
        homie homies chillout hanging hugged hugging hugs
        hangouts catchups sicko suss vibed
        sidequest sidequests glowup glowups cringy slaying
        slays unhinged ghost ghosts lurk
        lurks lurking lurked lurker lurkers doomscroll doomscrolling doomscrolled
        spoiler spoilers spoiled spoiling sneak peek post posts posted posting
        repost reposted reposting unfriend unfriended unfriending unfriends
        share sharing shared shares reshared reshare resharing reshares scroll
        scrolled scrolling scrolls tap tapped taps tapping clip clips clipped
        clipping reactions reacts reacted reacting notify
        notified notifying unsubscribing subscribe upload downloads downloading
        download downloaded retry retries retrying retried fixes fixing fixed
        reinstalling installs installing installed disconnect disconnected
        reconnect reconnected reconnecting reconnects restarted restarting
        headphones earphones smartwatch laptops touchscreen touchscreens
        mic mics voiceovers voicemail voicemails voicechat groupchat
        autocorrecting typos typo swipeable latency
        hotfixes workaround workarounds plugin plugins shortcuts shortcut
        dashboard dashboards recordings livestreamed
        roadmap roadmaps checklists checklist checkin
        deliverables reviews reviewed reviewing ping
        reschedule reschedules rescheduling timezone timezones
        trip trips commute commuting deliveries tracking
        rideshare rideshares shopping weekend weekends
        charger chargers battery batteries powerbank powerbanks
    """, 610)
    put("""
        i'm i've i'd i'll you're you've you'd you'll he's he'd he'll she's she'd
        she'll we're we've we'd we'll they're they've they'd they'll that's there's
        who's what's where's when's why's how's it's let's don't doesn't didn't
        won't wouldn't couldn't shouldn't can't isn't aren't wasn't weren't
        haven't hasn't hadn't mustn't mightn't needn't should've could've
        would've must've might've y'all ma'am o'clock c'mon it'd it'll there'll there'd
        here's how'd how'll what'll what'd who'd who'll
        where'd where'll when'd why'd that'd that'll
    """, 950)


def entries(code):
    weights = {}
    def put(line, freq):
        for word in line.split():
            weights[word] = max(weights.get(word, 0), freq)
    (russian if code == "ru" else english)(put)
    return weights.items()
