package io.github.benidrissa.lectio.text

/*
 * The shared text toolkit of Lectio, for French and English (other language codes fall back to neutral behaviour):
 *
 *   Lang          language detection                     (Lang.kt)
 *   Sentences     sentence boundaries                    (Sentences.kt)
 *   Words         tokens, stop words, stems, folding     (Words.kt, FrenchStemmer.kt, EnglishStemmer.kt, StopWords.kt)
 *   Fuzzy         finding a quotation in a text          (Fuzzy.kt)
 *   SpeechText    cleaning text before the voice reads   (SpeechText.kt)
 *   Keywords      TF-IDF key words                       (Keywords.kt)
 *   ContentBuilder  raw blocks to the document model     (ContentBuilder.kt)
 *
 * Other modules build against these signatures: keep every public name and parameter list stable.
 */
