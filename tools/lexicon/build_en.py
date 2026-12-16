"""Build the English swipe lexicon with Python 3.12 and msgpack 1.2.4.

Run in a separate work directory. The sorted TSV files are build inputs, not
user dictionaries. Sources are pinned by Git revision and SHA-256. Only build
machines access the network. Use --offline to reuse all six cached downloads.
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from urllib.request import Request, urlopen
import zipfile

import msgpack

ESDB = "92f7c7b7943e0f51d29a267cb5f402d5ed78f28b"
WORDNIK = "46e6215d0f90356afe9c8ba4be347e7e98cb425c"
UNIMORPH = "66e0e9e8e2dcd196da081a25a48e5c1fe3d8b49b"
WORDFREQ = "912caf64b657478d1dff1138efdc078947d54bb1"
RAW = "https://raw.githubusercontent.com/"
DATA = {
    "esdb.zip": (f"https://codeload.github.com/en-wl/wordlist/zip/{ESDB}",
                 "cbb7778646f2fbbc09319cd85054b49a8fab938946767746a612ce63471b9174"),
    "wordlist-20210729.txt": (f"{RAW}wordnik/wordlist/{WORDNIK}/wordlist-20210729.txt",
                             "bfd1b4eb4ade1ba81e84c7e24248b9a1aecec9d9baa427453b367a83e30e0451"),
    "wordnik-LICENSE": (f"{RAW}wordnik/wordlist/{WORDNIK}/LICENSE",
                        "a568f0ac4c7ad5248ff748387d41e39519811b4a3e07d7438c9d1465dd4c9339"),
    "eng": (f"{RAW}unimorph/eng/{UNIMORPH}/eng",
            "20a191cefdc7cad6fa74b00f49d6f658684f17b14541aae372e5a3d5a8c15c67"),
    "wf-large_en.msgpack.gz": (f"{RAW}rspeer/wordfreq/{WORDFREQ}/wordfreq/data/large_en.msgpack.gz",
                                "dffae8066b78dce0a6667cf5f58e567054f902674667090a7ac8a8a44628b05c"),
    "wf-NOTICE.md": (f"{RAW}rspeer/wordfreq/{WORDFREQ}/NOTICE.md",
                     "d9b104dafe63886af55e7cea7484824e32e12d4e1f57f319923dd643b36d6b15"),
}
WORD = re.compile("[a-z]{2,24}").fullmatch
# These words frequently represent messages in their own right. Keep a small
# explicit list rather than importing unfiltered personal names and mistypings.
CHAT = set("""
afk afaik asap atm bae bestie besties brb bro bros bruh btw cya delulu
dm dms dmmed dming dunno dw fomo fr frfr ftw fyi ghosted ghosting gonna
gotta gimme grats gtg haha hbu hella hm homie homies icymi idk ikr imo imho
irl istg iykyk jk legit lmao lol lols lowkey highkey meme memes meh mood
ngl nope np nvm ofc omg oomf pls plz pov rn rofl rizz rizzed rizzing selfie
selfies sheesh sis slay slayed slaying smh stoked sus tbh thx tldr tysm
vibe vibes vibing wanna wyd wdym wfh wtf yep yikes yolo yup yeet yeeted
yeeting zzz finna imma kinda lemme nah outta sorta brokey goated mid salty
lit fam slaps snatched simp simping hype hyped hyping cringe cringey cap
uncapped capper capping boomer zoomer fit glowup flex flexing
ratioed clapback troll trolling lurk lurking speedrun speedrunning speedruns
noob newbie newbies nerf nerfed nerfing buffed buffing respawn respawned
respawning gamer gamers gaming esports lootbox livestream livestreams
livestreaming livestreamed streamer streamers vlog vlogs vlogger vloggers
hashtag hashtags emoji emojis groupchat screenshot screenshots screenshotting
chatbot chatbots dev devs repo repos debugging debugged debug deploy deployed
deploying onboarding app apps apk offline online logins login logout signup
signups frontend backend refactor refactors refactoring refactored coding
blockchain crypto contactless smartwatch earbuds doomscroll doomscrolls
doomscrolled doomscrolling swipe swiped swiping swipes binge binged binging
unsubscribe unsubscribed unfollow unfollowed unfollowing unmute unmuted muted
repost reposts reposted reposting retweet retweets retweeted retweeting
unfriend unfriended unfriending upvote upvotes upvoted downvote downvotes
downvoted deepfake deepfakes clickbait collab collabs podcast
podcasts podcaster lurker lurkers fandom fandoms spoiler spoilers chatty
""".split())
# Curated contractions, not all possessives. Swipe keys omit punctuation.
CONTRACTIONS = """
ain't aren't can't can't've couldn't couldn't've could've didn't doesn't don't
hadn't hasn't haven't he'd he'd've he'll he's how'd how'll how're how's how've
i'd i'd've i'll i'm i've isn't it'd it'll it's let's might've mightn't must've
mustn't needn't oughtn't shan't she'd she'd've she'll she's shouldn't shouldn't've
should've somebody's someone's something's that'd that'll that's there'd there'll
there're there's there've they'd they'd've they'll they're they've wasn't we'd
we'd've we'll we're we've weren't what'd what'll what're what's what've when's
where'd where're where's where've who'd who'll who's who've why'd why's won't
wouldn't wouldn't've would've y'all y'all've y'know you'd you'd've you'll you're
you've c'mon d'oh g'day ma'am o'clock
""".split()
# High observed counts can belong to misspellings or unpunctuated contractions.
SKIP = set("""
alot definately definatly seperate recieved recieving beleive wierd tommorow
tommorrow teh thier hte tihs lmaoao youre theyre didnt doesnt wasnt couldnt
shouldnt wouldnt havent werent isnt cantve imhooo wontve wouldntve youve
ive dont im idkwhat atleast
""".split())


def fetch(directory: Path, offline: bool) -> None:
    directory.mkdir(parents=True, exist_ok=True)
    for filename, (url, expected) in DATA.items():
        path = directory / filename
        if path.exists():
            data = path.read_bytes()
        elif offline:
            raise FileNotFoundError(filename)
        else:
            with urlopen(Request(url, headers={"User-Agent": "Klavdia-Lexicon/1"}), timeout=180) as r:
                if not r.geturl().startswith("https://"):
                    raise ValueError("Insecure redirect")
                data = r.read()
        if hashlib.sha256(data).hexdigest() != expected:
            raise ValueError(f"SHA-256 mismatch: {filename}")
        if not path.exists():
            path.write_bytes(data)


def extract_esdb(source: Path) -> tuple[list[str], str]:
    # Use the publisher's CLI to respect its dialect, variant and usage flags.
    with TemporaryDirectory() as tmp:
        root = Path(tmp) / ("wordlist-" + ESDB)
        with zipfile.ZipFile(source) as archive:
            for member in archive.namelist():
                if not member.startswith(root.name + "/") or ".." in member.split("/"):
                    raise ValueError("Unsafe ESDB archive path")
            archive.extractall(tmp)
        env = dict(os.environ, PYTHONHASHSEED="0", PYTHONUTF8="1")
        for key in ("SCOWL_OPTS", "SCOWL_DB", "PYTHONPATH"):
            env.pop(key, None)
        subprocess.run([sys.executable, "-B", "combine.py", "create-db", "scowl.db"],
                       cwd=root, env=env, stdout=subprocess.DEVNULL, check=True)
        data = subprocess.check_output([
            sys.executable, "-B", "scowl", "word-list", "80", "A,B,Z,C", "2",
            "--regions=US,GB,CA", "--wo-poses=abbr", "--nosuggest", "--deaccent",
        ], cwd=root, env=env)
        terms = (root / "Copyright").read_text("utf-8").split("\n===\n", 1)[0]
        # Retain copyright, permission and source credits, omit the contact.
        terms = re.sub(r" <[^<>]+@[^<>]+>", "", terms)
    return data.decode("utf8").splitlines(), terms.strip()


def build(data: Path, speller: list[str]):
    buckets = msgpack.unpackb(gzip.decompress((data / "wf-large_en.msgpack.gz").read_bytes()), raw=False)
    if buckets[0] != {"format": "cB", "version": 1}:
        raise ValueError("Unexpected wordfreq format")
    # Integer centi-Zipf. A frequency of one in a million gives 300.
    z = {word: 900 - i for i, row in enumerate(buckets[1:]) for word in row}
    blocked = {w[:-2].lower() for w in speller if w.endswith("/!")} | SKIP
    common = {w for w in speller if WORD(w)}
    proper = {w.lower() for w in speller if w.istitle() and WORD(w.lower())} - common
    game = {s.strip('"') for s in (data / "wordlist-20210729.txt").read_text("utf8").splitlines()}
    accepted = common | {w for w in game if WORD(w) and len(w) >= 4 and w not in proper}
    # Accept inflections only with independent evidence for the word or its lemma.
    anchors = accepted | z.keys()
    for line in (data / "eng").read_text("utf8").splitlines():
        lemma, word, _ = line.split("\t")
        if not WORD(lemma) or not WORD(word) or len(word) < 4 or word in proper:
            continue
        if word in anchors or lemma in anchors:
            accepted.add(word)
    # Colloquial -in forms need independent evidence for both spellings.
    informal = {w for w in z if len(w) >= 4 and w.endswith("in") and z[w] >= 200
                and w + "g" in common and z.get(w + "g", 0) >= 250 and WORD(w) and w not in proper}

    def weight(word: str) -> int:
        estimate = min(400, max(1, round(10 ** ((z.get(word, 0) - 115) * 0.0082))))
        if word in CHAT:
            return max(48, estimate)
        return max(2 if word in common else 1, estimate)

    words = {w: weight(w) for w in accepted | informal | CHAT
             if w not in blocked and WORD(w) and len(set(w)) > 1
             and (len(w) > 3 or z.get(w, 0) >= 235 or w in CHAT)}
    contracted = {w: max(8, weight(w)) for w in CONTRACTIONS}
    return words, contracted


def save(path: Path, words: dict[str, int]) -> None:
    ordered = sorted(words.items(), key=lambda item: (-item[1], item[0]))
    with path.open("w", encoding="utf8", newline="\n") as f:
        for word, value in ordered:
            f.write(f"{word}\t{value}\n")
    print(path.name, len(words), hashlib.sha256(path.read_bytes()).hexdigest())


def output(data: Path, out: Path, speller: list[str], terms: str) -> None:
    words, contracted = build(data, speller)
    out.mkdir(parents=True, exist_ok=True)
    save(out / "en.tsv", words)
    save(out / "en.apostrophes.tsv", contracted)
    notice = f"""Klavdia · English supplementary swipe lexicon

This adaptation is licensed under CC BY-SA 4.0.
https://creativecommons.org/licenses/by-sa/4.0/
Selected lower-case English forms and spelling variants from multiple open
sources. Added informal vocabulary and contractions. Filtered and deduplicated
forms, transformed observed frequency bins into bounded integer ranking weights.
Weights are not raw counts. This license concerns the adapted dictionary.

1. English Speller Database (ESDB). Generated word list, size 80.
https://github.com/en-wl/wordlist/tree/{ESDB}
US, British and Canadian spellings. No Australian source or affix files.

{terms}

2. Wordnik. English word list, 2021-07-29.
https://github.com/wordnik/wordlist/tree/{WORDNIK}

{(data / "wordnik-LICENSE").read_text("utf8").strip()}

3. UniMorph contributors. English morphology, including English Wikimedia data.
https://github.com/unimorph/eng/tree/{UNIMORPH}
https://unimorph.github.io/
Wikipedia and Wiktionary contributors. Individual pages and edit histories
are available at https://en.wikipedia.org/ and https://en.wiktionary.org/.
The UniMorph English source is CC BY-SA 3.0.
https://creativecommons.org/licenses/by-sa/3.0/
The filtered, merged and weighted adaptation is CC BY-SA 4.0.

4. English frequency data from wordfreq. Credited to Robyn Speer.
https://github.com/rspeer/wordfreq/tree/{WORDFREQ}
SUBTLEX by Marc Brysbaert et al. is freely available data.
The data notice from the pinned source follows.

{(data / "wf-NOTICE.md").read_text("utf8").strip()}
"""
    clean = "\n".join(line.rstrip() for line in notice.splitlines()) + "\n"
    (out / "NOTICE-EN.txt").write_text(clean, encoding="utf8", newline="\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, default=Path("en-sources"))
    parser.add_argument("--out", type=Path, default=Path("en-built"))
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    fetch(args.cache, args.offline)
    output(args.cache, args.out, *extract_esdb(args.cache / "esdb.zip"))


if __name__ == "__main__":
    main()
