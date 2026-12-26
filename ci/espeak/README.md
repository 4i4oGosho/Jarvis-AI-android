# Bulgarian sounds for a British voice

The voice finds the sound of a word from its English spelling, so "Reni" comes out as "Reenee". These four files are the
data of eSpeak NG (GPL-3.0) as the voices ship it, with 32 more sounds added. `Names.kt` writes a Bulgarian word in letters
that no English word contains, and each of those letters has exactly one sound here. English itself is untouched: 2100
sentences and 9000 words give the same transcription, letter for letter, with the old data and with this one.

`build.sh` makes them again from the published sources: eSpeak NG at the very commit that sherpa-onnx 1.13.8 is built with.
Which sound the voices are asked for was chosen by ear, though not by a human one: whole Bulgarian sentences were spoken
with every candidate and given to a speech recogniser that knows Bulgarian (NVIDIA Parakeet TDT 0.6b v3). The ones it
understood best are in `sounds.py`.
