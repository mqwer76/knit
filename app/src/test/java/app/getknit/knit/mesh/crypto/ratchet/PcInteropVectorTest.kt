package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.identity.NodeId
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.MessageCrypto
import app.getknit.knit.mesh.crypto.PublicKeyBundle
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.ProfileContent
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.WireCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The PC interop anchor: every hex constant below was emitted by knit-pc's
 * `PcInteropVectorGenerator` (fixed keys, its own wire machinery), and this test opens those exact
 * bytes through the **phone's real** `WireCodec`, `MessageCrypto`, `NodeId` and `RatchetEngine` —
 * proving a PC-sealed DM verifies, decrypts and delivers as a phone frame, and the PC's identity
 * self-certifies the same way a phone's does. Regenerate both sides together after a wire change.
 */
class PcInteropVectorTest {
    // --- fixed keys (knit-pc fixture(n, seed) bytes) -------------------------------------------------

    private fun hex(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val phoneIkPriv =
        hex("3d444b525960676e757c838a91989fa6adb4bbc2c9d0d7dee5ecf3fa01080f16")
    private val phoneSpkPriv =
        hex("3e454c535a61686f767d848b9299a0a7aeb5bcc3cad1d8dfe6edf4fb02091017")
    private val phoneEkPriv =
        hex("3f464d545b626970777e858c939aa1a8afb6bdc4cbd2d9e0e7eef5fc030a1118")

    // --- the PC's emitted constants ------------------------------------------------------------------

    private val pcNodeId = "f7lgs4tdzf5lwcygb5hhsufmey"
    private val pcSpkPriv =
        hex("343b424950575e656c737a81888f969da4abb2b9c0c7ced5dce3eaf1f8ff060d")
    private val pcBundle =
        "omZzaWdQdWJYIPxo1Ij6/Kf6x9UKTBlfBdNDykLdDPSdsvBsoq+NKyOSZ2hwa2VQdWJYIHOQNMpH23ka0lJ3xhlgH+v6rGEZxazRYwEBfufeBYJV"
    private val rootHex = "0682bb297addb68912773a5002a40db3475a8f8d10d15bfe0482c3c44788aa29"

    private val phoneNodeId = "nxl5pyn6xstipyoab7lvoavplm"

    private val pcProfileSig =
        hex("822e7719953ecf3623673d12f073e5c47e0335c6994344b06bbfae6d168316f1b5f355a7080acfdb260dabd7b41a001b64b6b4921f07a8f6a577b4659fe7100c")
    private val pcProfileSigned =
        hex(
            "a564747970656770726f66696c65626964783070726f66696c652d66376c67733474647a66356c77637967623568687375666d65792d313730303030303030303030306873656e6465724964781a66376c67733474647a66356c77637967623568687375666d65796673656e7441741b0000018bcfe56800677061796c6f6164590141a7646e616d6569e5b7a5e4bd9ce69cba667374617475736a6f6e204b6e6974205043667075624b657978706f6d5a7a6157645164574a594950786f31496a362f4b66367839554b54426c6642644e44796b4c6444505364737642736f712b4e4b794f535a3268776132565164574a5949484f514e4d704832336b61306c4a3378686c67482b76367247455a78617a52597745426675666542594a566c70726f746f56657273696f6e016c6361706162696c69746965731819667072656b6579a362696401637075625820dc2797000a3b6953bf3991d18ebcb0a06a4ec6e1d9b4ba5bd85920c68502bf77637369675840b218b372d67e1083c051a7967c0a0c5ade4c5da7ddd02f5535c0613fd2e5780deb2069ee96d07c886d9a48f94c3011280ce80a9b9fc4bfe12a9f80ea7b77770f6776657273696f6e1b0000018bcfe56800",
        )

    private val pcAnswerSig =
        hex("e0bc34a304b8fe65d9d605053f3363d3103f7d7e64396fc9b9436ed5ea6542da7a8555a79352009c188a035589aa474dd19a3fb84538ea0725c4fa3e3e973e04")
    private val pcAnswerSigned =
        hex(
            "a6647479706564636861746269647643316e6838416e384b4c6f41577858756430754456516873656e6465724964781a66376c67733474647a66356c77637967623568687375666d65796673656e7441741b0000018bcfe56be86b726563697069656e744964781a6e786c3570796e367873746970796f6162376c766f6176706c6d677061796c6f616458aca163656e63a5617602656e6f6e63654c5a0014367232e9482a399db662637458525a5a7f6e10c9356ad5488c20802b89cfa6ea426df33c572ea12ec34ea856052a37c105cfa037577fc1339e6b83aadcd527a4fa5f0bdd8113c9d9539401e184aa20097d59402f7e81867ac379077a660574ad646b657973806172a46273650162656b58200cc14cb8b44149224000d127636b9d7ba85c80a03b2d95f511d774a78bbbab6d62706501616e00",
        )

    private val pcChatSig =
        hex("3c74bcaee68e650d2a001db2f91f3fd7fa56249d0512277e5cc2e6e3705eec56e623ce3f8c17d13a30d168ee14f721ed00b8cf788a041d7addd5528fdc7f9d09")
    private val pcChatSigned =
        hex(
            "a6647479706564636861746269647665494f7756793233534e564375457a4d445843786f516873656e6465724964781a66376c67733474647a66356c77637967623568687375666d65796673656e7441741b0000018bcfe56fd06b726563697069656e744964781a6e786c3570796e367873746970796f6162376c766f6176706c6d677061796c6f61645883a163656e63a5617602656e6f6e63654cd0d6cc0adde667e31568e4e66263745829937153268a24cb5220bbef36dfb5522f96a5b7767fdd2253e285885de95c2aa67fd3efc2f676df44c3646b657973806172a46273650162656b58200cc14cb8b44149224000d127636b9d7ba85c80a03b2d95f511d774a78bbbab6d62706501616e01",
        )
    private val pcChatBody = "PC 互操作向量"

    private val engine = RatchetEngine()

    @Test
    fun pcIdentitySelfCertifiesLikeAPhone() {
        val bundle = PublicKeyBundle.decode(pcBundle)!!
        assertEquals(pcNodeId, NodeId.fromPublicKeyBundle(bundle.encoded))
        assertNotNull(NodeId.toBytesOrNull(pcNodeId))
    }

    @Test
    fun pcProfileFrameVerifiesAndPins() {
        val env = WireCodec.decodeEnvelope(pcProfileSigned)!!
        assertEquals("profile", env.type)
        // FrameId.profileId shape: the sender bound into the id.
        assertEquals("profile-$pcNodeId-${env.sentAt}", env.id)
        // The payload carries the bundle; the signature verifies against it and self-certifies.
        val content = WireCodec.decodePayload<ProfileContent>(env.payload)!!
        val bundle = content.pubKey?.let(PublicKeyBundle::decode)!!
        assertTrue("profile signature must verify", MessageCrypto.verify(bundle, pcProfileSig, pcProfileSigned))
        assertEquals(pcNodeId, NodeId.fromPublicKeyBundle(bundle.encoded))
        // Send-time gates the phone applies toward the PC: v2 only, with a prekey.
        assertEquals(0L, (content.capabilities ?: 0L) and Protocol.CAP_CRYPTO_V3)
        assertNotNull("the phone seals v2 only toward CAP_RATCHET + a prekey", content.prekey)
        assertTrue((content.capabilities ?: 0L) and Protocol.CAP_RATCHET != 0L)
    }

    @Test
    fun pcResponderFramesOpenOnThePhoneEngine() {
        val pcBundle = PublicKeyBundle.decode(this.pcBundle)!!
        val pcIkPub = pcBundle.dhPublicKey()
        val phoneEkPub = RatchetCrypto.publicFromPrivate(phoneEkPriv)
        // The session root both sides hold. The phone is the session's initiator: its x3dhInitiate
        // must equal the root the PC derived from the intro it opened (x3dhRespond).
        val pcSpkPub = RatchetCrypto.publicFromPrivate(pcSpkPriv)
        val root =
            RatchetCrypto.x3dhInitiate(
                ikPriv = phoneIkPriv,
                ekPriv = phoneEkPriv,
                peerIkPub = pcIkPub,
                peerSpkPub = pcSpkPub,
            )
        assertEquals(rootHex, root.joinToString("") { "%02x".format(it) })

        // The phone's initiator session (as the intro left it, before the PC's answer landed).
        val now = 1_700_000_000_000L
        val session =
            RatchetEngine.SessionState(
                peerId = pcNodeId,
                confirmed = false,
                weAreInitiator = true,
                root = root,
                establishedAt = now,
                initEphPub = phoneEkPub,
                initPkid = 1,
                peerBasePub = pcIkPub,
                sendEpoch = 1,
                sendEpochPub = phoneEkPub,
                sendChainKey = ByteArray(32),
                sendCount = 1,
                sendEpochBaseEpoch = 0,
            )

        fun openPcFrame(
            sig: ByteArray,
            signed: ByteArray,
        ): MessageContent {
            // The frame signature, against the pinned PC bundle.
            val env = WireCodec.decodeEnvelope(signed)!!
            assertTrue("frame signature must verify", MessageCrypto.verify(pcBundle, sig, signed))
            val chat = WireCodec.decodePayload<ChatContent>(env.payload)!!
            val enc = chat.enc!!
            assertEquals(2, enc.v)
            assertEquals(0, enc.keys.size)
            val header = enc.r!!
            assertEquals("the PC (responder) bases on our epoch 1", 1, header.pe)
            val engineHeader =
                RatchetEngine.FrameHeader(
                    se = header.se,
                    ek = header.ek,
                    pe = header.pe,
                    n = header.n,
                    init = header.init?.let { RatchetEngine.InitPayload(it.eph, it.pkid, it.at) },
                    flags = 0,
                )
            val aad = MessageCrypto.header(env.id, env.senderId, env.sentAt, env.recipientId.orEmpty())
            val ctx =
                RatchetEngine.OpenContext(
                    selfNodeId = phoneNodeId,
                    peerId = pcNodeId,
                    session = session,
                    recvEpochs = emptyList(),
                    skippedMsgKeys = emptyList(),
                    ownBasePriv = phoneEkPriv,
                    ownIkPriv = phoneIkPriv,
                    peerIkPub = pcIkPub,
                    spkPrivForInit = phoneSpkPriv,
                )
            val outcome = engine.openSession(ctx, engineHeader, enc.nonce, enc.ct, aad, now + 5_000)
            val opened = outcome as? RatchetEngine.OpenOutcome.Opened
            assertNotNull("the PC frame must open: " + outcome, opened)
            return MessageContent.decode(opened!!.plaintext)!!
        }

        // The intro answer (a sealed CTL_PROFILE): what confirms the phone's session.
        val answer = openPcFrame(pcAnswerSig, pcAnswerSigned)
        assertEquals(8, answer.ctl)
        assertEquals("工作机", answer.pr?.name)

        // The chat DM: the bubble body, delivered.
        val chat = openPcFrame(pcChatSig, pcChatSigned)
        assertEquals(pcChatBody, chat.body)
        assertEquals(null, chat.ctl)
    }
}
