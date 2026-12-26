# The keyboard's English words

Makes the two files behind the English suggestions:

- `keyboard/src/main/assets/dicts/main_en-US.dict`: the words, how common each is, and what follows a word.
- `keyboard/src/main/assets/words/next_en.bin`: what starts a sentence, and what follows two words.

The words that are never offered are in `CleanWords.kt`, and nowhere else. The app checks every suggestion against it, so
a change there works without making these files again. In the dictionary they are marked, so typing them still counts as
spelled right.

## Making them

Put this in a folder and set `WORDS` to it:

| File | From | License |
| --- | --- | --- |
| `soda_train.parquet` | [SODA](https://huggingface.co/datasets/allenai/soda), everyday conversations (a quarter is used) | CC BY 4.0 |
| `tat_en.txt` | English sentences of [Tatoeba](https://tatoeba.org), number, tab, sentence | CC BY 2.0 |
| `tm_*.json` | [Taskmaster 1 and 2](https://github.com/google-research-datasets/Taskmaster) | CC BY 4.0 |
| `wf/` | the unpacked [wordfreq](https://github.com/rspeer/wordfreq) 3.1.1 wheel | data CC BY-SA 4.0 |
| `old.txt` | the English (US) list of the Android Open Source Project, tab separated: `W` word, frequency, flags; `B` word, next word, frequency; `S` word, shortcut, frequency | Apache 2.0 |

Then, with `pyarrow` and `msgpack`:

    python3 count.py
    python3 pack.py

A frequency is `255 + 8.5 * log2(share)`, the scale of the typing engine.

`engine.sh` builds the typing engine for a computer, so `SuggestQualityTest` can check what really comes out.

## next_en.bin

Little endian, each part starts at a multiple of 4:

1. `NXW1`, then four 32 bit numbers: words, bytes of the word list, entries, sentence starts
2. the word list, UTF-8, one per line; the first is empty and stands for the start of a sentence
3. a 32 bit key per entry, sorted: number of the first word * 65536 + number of the second
4. the best next word of every entry (16 bit), then the second best of every entry, up to the fourth; 0 is none
5. their frequencies in the same order, 8 bit
6. the sentence starts: word and frequency, 16 bit each
