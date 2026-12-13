// OpenMW-DS for Linux: the engine side of the bottom-screen connection.
//
// androidmain.cpp is compiled unchanged against linux/jni/jni.h. Its "calls into Kotlin"
// (JNIEnv::CallStaticVoidMethod) arrive here and go out on a Unix socket to the bottom-screen
// program as 'C' frames; that program's requests come back as 'N' frames and are turned into
// calls of androidmain.cpp's Java_org_openmw_EngineActivity_* functions (see the generated
// companion_jni_table.cpp). Wire format: linux/PROTOCOL.md.
//
// Threads: callbacks come from the engine thread (lines, HUD visibility) and the OSG render
// thread (map images); one I/O thread accepts the bottom-screen program, reads its frames and
// runs its native calls (as Kotlin's UI thread does on Android); one writer thread sends.
// Nothing here ever blocks the game: if the bottom screen falls behind, frames are dropped
// (map images first) instead of waiting for it.

#include "companion_linux.hpp"

#include <components/debug/debuglog.hpp>

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <map>
#include <memory>
#include <mutex>
#include <thread>
#include <tuple>

#include <cerrno>
#include <fcntl.h>
#include <poll.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>

extern "C" void Java_org_openmw_EngineActivity_installCompanionSink(JNIEnv*, jobject);

namespace
{
    using Bytes = std::vector<uint8_t>;

    constexpr uint32_t kMaxFrame = 64u * 1024u * 1024u;
    constexpr size_t kQueueLimitBytes = 96u * 1024u * 1024u;  // live frames waiting to be sent
    constexpr size_t kReplayLineLimit = 20000;                 // recent lines kept for a (re)connect
    constexpr size_t kReplayImageLimitBytes = 160u * 1024u * 1024u;

    // ---- wire helpers -------------------------------------------------------------------

    struct Writer
    {
        Bytes b;
        void u8(uint8_t v) { b.push_back(v); }
        void u32(uint32_t v)
        {
            for (int i = 0; i < 4; ++i)
                b.push_back(static_cast<uint8_t>(v >> (8 * i)));
        }
        void i32(int32_t v) { u32(static_cast<uint32_t>(v)); }
        void f32(float v)
        {
            uint32_t u;
            std::memcpy(&u, &v, 4);
            u32(u);
        }
        void str(const std::string& s)
        {
            u32(static_cast<uint32_t>(s.size()));
            b.insert(b.end(), s.begin(), s.end());
        }
        void bytes(const void* p, size_t n)
        {
            u32(static_cast<uint32_t>(n));
            const auto* c = static_cast<const uint8_t*>(p);
            b.insert(b.end(), c, c + n);
        }
    };

    struct Reader
    {
        const uint8_t* p;
        size_t n;
        size_t at = 0;
        bool ok = true;
        bool need(size_t k)
        {
            if (!ok || n - at < k)
                ok = false;
            return ok;
        }
        uint8_t u8() { return need(1) ? p[at++] : 0; }
        uint32_t u32()
        {
            if (!need(4))
                return 0;
            uint32_t v = 0;
            for (int i = 0; i < 4; ++i)
                v |= static_cast<uint32_t>(p[at++]) << (8 * i);
            return v;
        }
        int32_t i32() { return static_cast<int32_t>(u32()); }
        float f32()
        {
            uint32_t u = u32();
            float f;
            std::memcpy(&f, &u, 4);
            return f;
        }
        std::string str()
        {
            uint32_t k = u32();
            if (!need(k))
                return {};
            std::string s(reinterpret_cast<const char*>(p + at), k);
            at += k;
            return s;
        }
    };

    // A complete frame: u32 length (of everything after it), u8 type, payload.
    std::shared_ptr<const Bytes> makeFrame(uint8_t type, const Bytes& payload)
    {
        Writer w;
        w.u32(static_cast<uint32_t>(payload.size() + 1));
        w.u8(type);
        w.b.insert(w.b.end(), payload.begin(), payload.end());
        return std::make_shared<const Bytes>(std::move(w.b));
    }

    // ---- the connection -----------------------------------------------------------------

    struct Outgoing
    {
        std::shared_ptr<const Bytes> frame;
        bool droppable; // map images may be dropped under pressure; lines may not
    };

    class Link
    {
    public:
        static Link& get()
        {
            // Never destroyed: its threads run until the process ends, and destroying the
            // mutex/condition variable under them at exit would hang the game on quit.
            static Link* link = new Link;
            return *link;
        }

        void start();

        // From any thread. Sends to the bottom screen if one is connected, and remembers it
        // for the next one that connects.
        void callback(const std::string& method, std::shared_ptr<const Bytes> frame, bool isLine,
            const std::string& replayKey);

        // From any thread. A frame of its own type (not a JNI callback). With sticky, the newest
        // one of that type is also sent to every bottom screen that connects later, before 'E'.
        void sendRaw(uint8_t type, const Bytes& payload, bool sticky);

    private:
        void ioLoop();
        void writerLoop();
        void onClientFrame(uint8_t type, Reader& r);
        void sendNow(std::shared_ptr<const Bytes> frame, bool droppable);
        void greet();
        void dropClient(const char* why);

        std::string mPath;
        int mListen = -1;

        std::mutex mMutex; // guards everything below
        std::condition_variable mCv;
        int mClient = -1;
        uint64_t mClientGen = 0;
        // Sockets are only ever closed by the I/O thread, and never while the writer is in
        // send() on them: closing early would let the game reuse the number for a file, and
        // the writer would then write into that file.
        std::vector<int> mPendingClose;
        int mWriterFd = -1;
        std::deque<Outgoing> mQueue;
        size_t mQueueBytes = 0;
        uint64_t mDropped = 0;
        std::deque<std::shared_ptr<const Bytes>> mReplayLines;
        // Latest image per key (method + its leading ints), in arrival order for replay.
        std::map<std::string, std::pair<uint64_t, std::shared_ptr<const Bytes>>> mReplayImages;
        uint64_t mImageSeq = 0;
        size_t mReplayImageBytes = 0;
        std::map<uint8_t, std::shared_ptr<const Bytes>> mSticky;
    };

    void Link::sendRaw(uint8_t type, const Bytes& payload, bool sticky)
    {
        auto frame = makeFrame(type, payload);
        std::lock_guard lock(mMutex);
        if (sticky)
            mSticky[type] = frame;
        if (mClient >= 0)
            sendNow(frame, false);
    }

    void Link::start()
    {
        if (const char* p = std::getenv("OPENMW_DS_SOCKET"); p && *p)
            mPath = p;
        else if (const char* rt = std::getenv("XDG_RUNTIME_DIR"); rt && *rt)
            mPath = std::string(rt) + "/openmw-ds.sock";
        else
            mPath = "/tmp/openmw-ds-" + std::to_string(getuid()) + ".sock";

        mListen = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
        sockaddr_un addr{};
        addr.sun_family = AF_UNIX;
        if (mListen < 0 || mPath.size() >= sizeof(addr.sun_path))
        {
            Log(Debug::Error) << "OpenMW-DS: cannot create the bottom-screen socket";
            return;
        }
        std::strncpy(addr.sun_path, mPath.c_str(), sizeof(addr.sun_path) - 1);
        unlink(mPath.c_str()); // a stale one from a crashed run
        if (bind(mListen, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) != 0 || listen(mListen, 2) != 0)
        {
            Log(Debug::Error) << "OpenMW-DS: cannot listen on " << mPath << ": " << std::strerror(errno);
            close(mListen);
            mListen = -1;
            return;
        }
        chmod(mPath.c_str(), 0600);
        Log(Debug::Info) << "OpenMW-DS: bottom-screen socket " << mPath << " (protocol "
                         << OpenMWDS::kProtocolVersion << ", " << OpenMWDS::nativeTable().size()
                         << " native functions)";
        std::thread([this] { ioLoop(); }).detach();
        std::thread([this] { writerLoop(); }).detach();
    }

    void Link::callback(
        const std::string& method, std::shared_ptr<const Bytes> frame, bool isLine, const std::string& replayKey)
    {
        std::lock_guard lock(mMutex);
        if (isLine)
        {
            mReplayLines.push_back(frame);
            if (mReplayLines.size() > kReplayLineLimit)
                mReplayLines.pop_front();
        }
        else if (!replayKey.empty())
        {
            auto& slot = mReplayImages[replayKey];
            if (slot.second)
                mReplayImageBytes -= slot.second->size();
            slot = { ++mImageSeq, frame };
            mReplayImageBytes += frame->size();
            while (mReplayImageBytes > kReplayImageLimitBytes && !mReplayImages.empty())
            {
                auto oldest = std::min_element(mReplayImages.begin(), mReplayImages.end(),
                    [](const auto& a, const auto& b) { return a.second.first < b.second.first; });
                mReplayImageBytes -= oldest->second.second->size();
                mReplayImages.erase(oldest);
            }
        }
        if (mClient < 0)
            return;
        if (mQueueBytes + frame->size() > kQueueLimitBytes)
        {
            // Make room by dropping queued images, never lines.
            for (auto it = mQueue.begin(); it != mQueue.end() && mQueueBytes + frame->size() > kQueueLimitBytes;)
            {
                if (it->droppable)
                {
                    mQueueBytes -= it->frame->size();
                    it = mQueue.erase(it);
                    ++mDropped;
                }
                else
                    ++it;
            }
            if (mQueueBytes + frame->size() > kQueueLimitBytes && !isLine)
            {
                ++mDropped;
                return;
            }
        }
        mQueueBytes += frame->size();
        mQueue.push_back({ std::move(frame), !isLine });
        mCv.notify_one();
        (void)method;
    }

    // Caller holds mMutex.
    void Link::sendNow(std::shared_ptr<const Bytes> frame, bool droppable)
    {
        mQueueBytes += frame->size();
        mQueue.push_back({ std::move(frame), droppable });
        mCv.notify_one();
    }

    // Caller holds mMutex. Hello, the native table, then everything remembered.
    void Link::greet()
    {
        Writer w;
        w.u32(OpenMWDS::kProtocolVersion);
        w.str("openmw-ds-linux");
        const auto& table = OpenMWDS::nativeTable();
        w.u32(static_cast<uint32_t>(table.size()));
        for (const auto& n : table)
        {
            w.str(n.name);
            w.str(n.signature);
        }
        sendNow(makeFrame('H', w.b), false);

        std::vector<std::pair<uint64_t, std::shared_ptr<const Bytes>>> images;
        for (const auto& [key, v] : mReplayImages)
            images.push_back(v);
        std::sort(images.begin(), images.end(), [](const auto& a, const auto& b) { return a.first < b.first; });
        for (const auto& [seq, frame] : images)
            sendNow(frame, true);
        for (const auto& frame : mReplayLines)
            sendNow(frame, false);
        for (const auto& [type, frame] : mSticky)
            sendNow(frame, false);
        // Marks the end of the replay: what follows is live.
        sendNow(makeFrame('E', {}), false);
    }

    // Caller holds mMutex.
    void Link::dropClient(const char* why)
    {
        if (mClient < 0)
            return;
        Log(Debug::Info) << "OpenMW-DS: bottom screen disconnected (" << why << ")";
        shutdown(mClient, SHUT_RDWR); // wakes up poll() and send() on it
        mPendingClose.push_back(mClient);
        mClient = -1;
        ++mClientGen;
        mQueue.clear();
        mQueueBytes = 0;
        mCv.notify_all();
    }

    void Link::ioLoop()
    {
        Bytes inbuf;
        for (;;)
        {
            int client;
            {
                std::lock_guard lock(mMutex);
                client = mClient;
                for (auto it = mPendingClose.begin(); it != mPendingClose.end();)
                {
                    if (*it != mWriterFd)
                    {
                        close(*it);
                        it = mPendingClose.erase(it);
                    }
                    else
                        ++it;
                }
            }
            pollfd fds[2] = { { mListen, POLLIN, 0 }, { client, POLLIN, 0 } };
            const int n = poll(fds, client >= 0 ? 2 : 1, 250);
            if (n < 0 && errno != EINTR)
                return;
            if (n <= 0)
                continue;

            if (fds[0].revents & POLLIN)
            {
                const int c = accept4(mListen, nullptr, nullptr, SOCK_CLOEXEC);
                if (c >= 0)
                {
                    std::lock_guard lock(mMutex);
                    if (mClient >= 0)
                        dropClient("replaced by a new connection");
                    mClient = c;
                    ++mClientGen;
                    inbuf.clear();
                    Log(Debug::Info) << "OpenMW-DS: bottom screen connected";
                    greet();
                }
                continue;
            }
            if (client >= 0 && (fds[1].revents & (POLLIN | POLLHUP | POLLERR)))
            {
                uint8_t buf[65536];
                const ssize_t got = recv(client, buf, sizeof(buf), 0);
                if (got <= 0)
                {
                    std::lock_guard lock(mMutex);
                    if (mClient == client)
                        dropClient(got == 0 ? "closed" : std::strerror(errno));
                    inbuf.clear();
                    continue;
                }
                inbuf.insert(inbuf.end(), buf, buf + got);
                size_t at = 0;
                while (inbuf.size() - at >= 4)
                {
                    Reader len{ inbuf.data() + at, 4 };
                    const uint32_t frameLen = len.u32();
                    if (frameLen == 0 || frameLen > kMaxFrame)
                    {
                        std::lock_guard lock(mMutex);
                        if (mClient == client)
                            dropClient("bad frame");
                        inbuf.clear();
                        at = 0;
                        break;
                    }
                    if (inbuf.size() - at - 4 < frameLen)
                        break;
                    Reader r{ inbuf.data() + at + 5, frameLen - 1 };
                    onClientFrame(inbuf[at + 4], r);
                    at += 4 + frameLen;
                }
                inbuf.erase(inbuf.begin(), inbuf.begin() + static_cast<long>(at));
            }
        }
    }

    JNIEnv g_env;
    JavaVM g_vm;
    std::atomic<OpenMWDS::KeyHandler> g_keyHandler{ nullptr };

    void Link::onClientFrame(uint8_t type, Reader& r)
    {
        switch (type)
        {
            case 'H': // hello from the bottom screen: protocol, program name
            {
                const uint32_t version = r.u32();
                const std::string who = r.str();
                Log(Debug::Info) << "OpenMW-DS: bottom screen is " << who << " (protocol " << version << ")";
                break;
            }
            case 'N': // native call: u32 id, str name, u8 argc, args; reply 'R' when id != 0
            {
                const uint32_t id = r.u32();
                const std::string name = r.str();
                const uint8_t argc = r.u8();
                std::vector<OpenMWDS::NativeArg> args(argc);
                for (auto& a : args)
                {
                    a.type = static_cast<char>(r.u8());
                    switch (a.type)
                    {
                        case 'Z':
                            a.i = r.u8();
                            break;
                        case 'I':
                            a.i = r.i32();
                            break;
                        case 'F':
                            a.f = r.f32();
                            break;
                        case 'S':
                            a.s = r.str();
                            break;
                        default:
                            r.ok = false;
                    }
                }
                OpenMWDS::NativeResult result;
                const bool ok = r.ok && OpenMWDS::invokeNative(&g_env, name, args, result);
                if (!ok)
                    Log(Debug::Warning) << "OpenMW-DS: bottom screen asked for unknown or mistyped native " << name;
                if (id != 0)
                {
                    Writer w;
                    w.u32(id);
                    w.u8(ok ? 1 : 0);
                    w.str(result.type);
                    if (result.type == "Z" || result.type == "I")
                        w.i32(result.i);
                    else if (result.type == "S")
                        w.str(result.s);
                    else if (result.type == "[I")
                    {
                        w.u32(static_cast<uint32_t>(result.ints.size()));
                        for (int32_t v : result.ints)
                            w.i32(v);
                    }
                    else if (result.type == "[F")
                    {
                        w.u32(static_cast<uint32_t>(result.floats.size()));
                        for (float v : result.floats)
                            w.f32(v);
                    }
                    std::lock_guard lock(mMutex);
                    if (mClient >= 0)
                        sendNow(makeFrame('R', w.b), false);
                }
                break;
            }
            case 'K': // key: u8 down, i32 Android key code (SDLActivity.onNativeKeyDown/Up on Android)
            {
                const bool down = r.u8() != 0;
                const int32_t code = r.i32();
                if (!r.ok)
                    break;
                if (auto handler = g_keyHandler.load())
                    handler(down, code);
                else
                    Log(Debug::Warning) << "OpenMW-DS: bottom screen pressed key " << code << " but no key handler is installed";
                break;
            }
            case 'P': // ping: echo the payload back as 'p'
            {
                Bytes echo(r.p, r.p + r.n);
                std::lock_guard lock(mMutex);
                if (mClient >= 0)
                    sendNow(makeFrame('p', echo), false);
                break;
            }
            default:
                break; // unknown frames are ignored, so newer programs can talk to older engines
        }
    }

    void Link::writerLoop()
    {
        for (;;)
        {
            Outgoing out;
            int fd;
            uint64_t gen;
            {
                std::unique_lock lock(mMutex);
                mCv.wait(lock, [&] { return mClient >= 0 && !mQueue.empty(); });
                out = std::move(mQueue.front());
                mQueue.pop_front();
                mQueueBytes -= out.frame->size();
                fd = mClient;
                gen = mClientGen;
                mWriterFd = fd;
            }
            const Bytes& f = *out.frame;
            size_t sent = 0;
            while (sent < f.size())
            {
                const ssize_t w = send(fd, f.data() + sent, f.size() - sent, MSG_NOSIGNAL);
                if (w < 0 && errno == EINTR)
                    continue;
                if (w <= 0)
                {
                    std::lock_guard lock(mMutex);
                    if (mClientGen == gen)
                        dropClient(std::strerror(errno));
                    break;
                }
                sent += static_cast<size_t>(w);
            }
            std::lock_guard lock(mMutex);
            mWriterFd = -1;
        }
    }

    // ---- turning a JNI static call into a 'C' frame ------------------------------------

    // Splits "(IIIIIFFFFF[B)V" into argument codes: "I", "F", "Z", "[B", "S" (any object
    // type that is java.lang.String), "[I", "[F". Anything else -> empty (unsupported).
    std::vector<std::string> argCodes(const std::string& sig)
    {
        std::vector<std::string> out;
        size_t i = sig.find('(');
        if (i == std::string::npos)
            return {};
        for (++i; i < sig.size() && sig[i] != ')'; ++i)
        {
            const char c = sig[i];
            if (c == 'I' || c == 'F' || c == 'Z')
                out.emplace_back(1, c);
            else if (c == '[' && i + 1 < sig.size())
            {
                out.push_back(sig.substr(i, 2));
                ++i;
            }
            else if (c == 'L')
            {
                const size_t end = sig.find(';', i);
                if (end == std::string::npos || sig.compare(i, end - i + 1, "Ljava/lang/String;") != 0)
                    return {};
                out.emplace_back("S");
                i = end;
            }
            else
                return {};
        }
        return out;
    }
}

// ---- the JNI stand-in (declared in linux/jni/jni.h) ---------------------------------------

jint _JNIEnv::GetJavaVM(JavaVM** vm)
{
    *vm = &g_vm;
    return JNI_OK;
}

jclass _JNIEnv::FindClass(const char* name)
{
    auto* c = new _jclass;
    c->name = name ? name : "";
    return c;
}

jobject _JNIEnv::NewGlobalRef(jobject obj)
{
    // Only used for the EngineActivity class, which lives for the whole run: hand out a copy
    // that is never freed, so DeleteLocalRef of the original stays correct.
    if (auto* c = dynamic_cast<_jclass*>(obj))
    {
        auto* g = new _jclass;
        g->name = c->name;
        return g;
    }
    return obj;
}

void _JNIEnv::DeleteGlobalRef(jobject obj)
{
    delete obj;
}

void _JNIEnv::DeleteLocalRef(jobject obj)
{
    delete obj;
}

jmethodID _JNIEnv::GetStaticMethodID(jclass, const char* name, const char* sig)
{
    // Lives for the whole run, like a real jmethodID.
    return new _jmethodID{ name ? name : "", sig ? sig : "" };
}

void _JNIEnv::CallStaticVoidMethod(jclass, jmethodID method, ...)
{
    if (method == nullptr)
        return;
    const std::vector<std::string> codes = argCodes(method->signature);
    if (codes.empty() && method->signature.rfind("()", 0) != 0)
    {
        static std::once_flag warned;
        std::call_once(warned, [&] {
            Log(Debug::Warning) << "OpenMW-DS: unsupported callback signature " << method->name << method->signature;
        });
        return;
    }

    Writer w;
    w.str(method->name);
    w.str(method->signature);
    std::string replayKey = method->name;
    int leadingInts = 0;
    const bool isLine = method->name == "onCompanionLine";

    va_list ap;
    va_start(ap, method);
    for (const std::string& c : codes)
    {
        if (c == "I")
        {
            const int v = va_arg(ap, int);
            w.i32(v);
            // Images are remembered per (method, first ints) - e.g. one per map segment.
            if (leadingInts < 3)
            {
                replayKey += ":" + std::to_string(v);
                ++leadingInts;
            }
        }
        else if (c == "Z")
            w.u8(static_cast<uint8_t>(va_arg(ap, int) != 0));
        else if (c == "F")
            w.f32(static_cast<float>(va_arg(ap, double)));
        else if (c == "S")
        {
            auto* s = va_arg(ap, jstring);
            w.str(s ? s->utf8 : std::string());
        }
        else if (c == "[B")
        {
            auto* a = va_arg(ap, jbyteArray);
            if (a)
                w.bytes(a->data.data(), a->data.size());
            else
                w.u32(0);
        }
        else if (c == "[I")
        {
            auto* a = va_arg(ap, jintArray);
            w.u32(a ? static_cast<uint32_t>(a->data.size()) : 0);
            if (a)
                for (jint v : a->data)
                    w.i32(v);
        }
        else if (c == "[F")
        {
            auto* a = va_arg(ap, jfloatArray);
            w.u32(a ? static_cast<uint32_t>(a->data.size()) : 0);
            if (a)
                for (jfloat v : a->data)
                    w.f32(v);
        }
    }
    va_end(ap);

    // Images and other state are kept per key; a plain state flag (e.g. HUD visibility) is
    // kept as its latest value.
    Link::get().callback(method->name, makeFrame('C', w.b), isLine, isLine ? std::string() : replayKey);
}

jstring _JNIEnv::NewStringUTF(const char* utf8)
{
    auto* s = new _jstring;
    s->utf8 = utf8 ? utf8 : "";
    return s;
}

const char* _JNIEnv::GetStringUTFChars(jstring str, jboolean* isCopy)
{
    if (isCopy)
        *isCopy = JNI_FALSE;
    return str ? str->utf8.c_str() : "";
}

void _JNIEnv::ReleaseStringUTFChars(jstring, const char*) {}

jsize _JNIEnv::GetStringUTFLength(jstring str)
{
    return str ? static_cast<jsize>(str->utf8.size()) : 0;
}

jbyteArray _JNIEnv::NewByteArray(jsize length)
{
    auto* a = new _jbyteArray;
    a->data.resize(static_cast<size_t>(std::max<jsize>(length, 0)));
    return a;
}

void _JNIEnv::SetByteArrayRegion(jbyteArray array, jsize start, jsize length, const jbyte* buf)
{
    if (array && start >= 0 && length >= 0 && static_cast<size_t>(start) + length <= array->data.size())
        std::memcpy(array->data.data() + start, buf, static_cast<size_t>(length));
}

jintArray _JNIEnv::NewIntArray(jsize length)
{
    auto* a = new _jintArray;
    a->data.resize(static_cast<size_t>(std::max<jsize>(length, 0)));
    return a;
}

void _JNIEnv::SetIntArrayRegion(jintArray array, jsize start, jsize length, const jint* buf)
{
    if (array && start >= 0 && length >= 0 && static_cast<size_t>(start) + length <= array->data.size())
        std::memcpy(array->data.data() + start, buf, static_cast<size_t>(length) * sizeof(jint));
}

jfloatArray _JNIEnv::NewFloatArray(jsize length)
{
    auto* a = new _jfloatArray;
    a->data.resize(static_cast<size_t>(std::max<jsize>(length, 0)));
    return a;
}

void _JNIEnv::SetFloatArrayRegion(jfloatArray array, jsize start, jsize length, const jfloat* buf)
{
    if (array && start >= 0 && length >= 0 && static_cast<size_t>(start) + length <= array->data.size())
        std::memcpy(array->data.data() + start, buf, static_cast<size_t>(length) * sizeof(jfloat));
}

jsize _JNIEnv::GetArrayLength(jarray array)
{
    if (auto* b = dynamic_cast<_jbyteArray*>(array))
        return static_cast<jsize>(b->data.size());
    if (auto* i = dynamic_cast<_jintArray*>(array))
        return static_cast<jsize>(i->data.size());
    if (auto* f = dynamic_cast<_jfloatArray*>(array))
        return static_cast<jsize>(f->data.size());
    return 0;
}

jboolean _JNIEnv::ExceptionCheck()
{
    return JNI_FALSE; // nothing on the Linux side throws
}

void _JNIEnv::ExceptionClear() {}
void _JNIEnv::ExceptionDescribe() {}

jint _JavaVM::AttachCurrentThread(JNIEnv** env, void*)
{
    *env = &g_env;
    return JNI_OK;
}

jint _JavaVM::DetachCurrentThread()
{
    return JNI_OK;
}

jint _JavaVM::GetEnv(void** env, jint)
{
    *env = &g_env;
    return JNI_OK;
}

void OpenMWDS::sendFrame(uint8_t type, const std::vector<uint8_t>& payload, bool sticky)
{
    Link::get().sendRaw(type, payload, sticky);
}

bool OpenMWDS::callNative(const std::string& name, const std::vector<NativeArg>& args, NativeResult& result)
{
    return invokeNative(&g_env, name, args, result);
}

// Defined by companion_sdl.cpp in the game (SDL parts); absent in the connection test.
extern "C" __attribute__((weak)) void companionLinuxStartSdl();

void OpenMWDS::setKeyHandler(KeyHandler handler)
{
    g_keyHandler.store(handler);
}

extern "C" void companionLinuxStart()
{
    static std::once_flag once;
    std::call_once(once, [] {
        Link::get().start();
        // What EngineActivity does on Android once the engine is up: resolve the callbacks
        // and start forwarding COMPANION_ lines.
        Java_org_openmw_EngineActivity_installCompanionSink(&g_env, nullptr);
        if (companionLinuxStartSdl)
            companionLinuxStartSdl();
    });
}
