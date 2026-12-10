package ru.gigapisar.model

object ModelConfig {
    const val DIRECTORY_NAME = "gigaam"

    // GigaAM v4 (RNN-T, int8): the same archive the desktop apps use.
    const val ARCHIVE_URL =
        "https://github.com/moznoazachem/giga-pisar-cli/releases/download/v1.1/gigaam-v4-onnx-int8.tar.gz"
    const val ARCHIVE_SIZE = 171_505_977L
    const val ARCHIVE_SHA256 =
        "dfbb74697a53c9d30d5f2ac840352e7876f7dfdaa8d556bc9472a978ccb1b165"

    const val ENCODER_FILE_NAME = "v4_rnnt_encoder.onnx"
    const val ADVANCE_FILE_NAME = "v4_rnnt_advance.onnx"
    const val TOKENIZER_FILE_NAME = "v4_rnnt_e2e_tokenizer.model"
    const val CONFIG_FILE_NAME = "v4_rnnt.yaml"
    const val READY_FILE_NAME = ".ready4"

    /** What the archive must hold, with the exact size of each file. */
    val FILES =
        mapOf(
            ENCODER_FILE_NAME to 240_476_065L,
            ADVANCE_FILE_NAME to 12_753_376L,
            TOKENIZER_FILE_NAME to 14_686L,
            CONFIG_FILE_NAME to 1_786L,
        )

    // GigaAM v3 (CTC), the model before 0.2.18. Never downloaded any more: it keeps
    // dictation working after an update until v4 is on the phone, then it is deleted.
    const val LEGACY_MODEL_FILE_NAME = "v3_e2e_ctc.int8.onnx"
    const val LEGACY_VOCAB_FILE_NAME = "v3_e2e_ctc_vocab.txt"
    const val LEGACY_READY_FILE_NAME = ".ready"
    const val LEGACY_MODEL_SIZE = 224_893_347L
    const val LEGACY_VOCAB_SIZE = 257
}
