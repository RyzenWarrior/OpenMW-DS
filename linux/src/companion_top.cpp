// OpenMW-DS for Linux: the companion's top-screen panels.
//
// On Android, EngineActivity adds Compose windows over the game for the conversation history,
// combat health, alchemy/enchanting/spellmaking readouts, the DS map's top half, split looting
// and barter grids, persuasion, level-up, FPS and the journal draft. On Linux the bottom-screen
// app draws the same composables off screen, into shared memory this file creates; here they are
// drawn over the game after its own GUI, and taps on them are passed back.
//
//   shared memory: 64-byte header, then width*height BGRA pixels (Skia's N32, premultiplied)
//     char[8] "OMWDSTOP", u32 version, u32 width, u32 height, u32 stride,
//     u32 seq   (bottom screen: +1 after each finished frame)
//     u32 flags (bottom screen: 1 = something to show, 2 = it takes taps)
//   'W' frame to the bottom screen: str path, u32 width, u32 height, u32 header size
//   't' frame to the bottom screen: u8 action (0 down, 1 move, 2 up), f32 x, f32 y (pixels)
//
// A press goes to the panels when they take taps and the pixel under it is not transparent;
// the rest of that press then goes there too and the game does not see it. Everything else is
// the game's. Built into the game only (OSG + SDL).

#include "companion_linux.hpp"

#include <components/debug/debuglog.hpp>

#include <osg/BlendFunc>
#include <osg/Camera>
#include <osg/Geometry>
#include <osg/Image>
#include <osg/NodeCallback>
#include <osg/Program>
#include <osg/Shader>
#include <osg/Texture2D>
#include <osg/Uniform>
#include <osgViewer/Viewer>

#include <SDL_events.h>
#include <SDL_video.h>

#include <atomic>
#include <cstdlib>
#include <cerrno>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>

namespace
{
    constexpr uint32_t kVersion = 1;
    constexpr size_t kHeaderSize = 64;

    struct Header
    {
        char magic[8];
        uint32_t version;
        uint32_t width;
        uint32_t height;
        uint32_t stride;
        uint32_t seq;
        uint32_t flags;
    };
    static_assert(sizeof(Header) <= kHeaderSize);

    enum Flags : uint32_t
    {
        Visible = 1,
        TakesTaps = 2,
    };

    const char* kVert = R"(#version 120
varying vec2 uv;
void main()
{
    gl_Position = vec4(gl_Vertex.xyz, 1.0);
    uv = gl_MultiTexCoord0.xy;
}
)";

    const char* kFrag = R"(#version 120
uniform sampler2D panels;
varying vec2 uv;
void main()
{
    gl_FragData[0] = texture2D(panels, uv);
}
)";

    class Top
    {
    public:
        static Top& get()
        {
            static Top* t = new Top; // never destroyed, like the link
            return *t;
        }

        void attach(osg::Group* guiRoot, osgViewer::Viewer* viewer)
        {
            mViewer = viewer;
            mCamera = new osg::Camera;
            mCamera->setName("OpenMW-DS top-screen panels");
            mCamera->setReferenceFrame(osg::Transform::ABSOLUTE_RF);
            mCamera->setProjectionResizePolicy(osg::Camera::FIXED);
            mCamera->setProjectionMatrix(osg::Matrix::identity());
            mCamera->setViewMatrix(osg::Matrix::identity());
            // After OpenMW's own GUI camera (order 0), like Android's panels over the game window.
            mCamera->setRenderOrder(osg::Camera::POST_RENDER, 10);
            mCamera->setClearMask(GL_NONE);
            mCamera->setAllowEventFocus(false);
            mCamera->setCullingActive(false);

            mImage = new osg::Image;
            mTexture = new osg::Texture2D;
            mTexture->setDataVariance(osg::Object::DYNAMIC);
            mTexture->setResizeNonPowerOfTwoHint(false);
            mTexture->setUnRefImageDataAfterApply(false);
            mTexture->setFilter(osg::Texture::MIN_FILTER, osg::Texture::LINEAR);
            mTexture->setFilter(osg::Texture::MAG_FILTER, osg::Texture::LINEAR);
            mTexture->setWrap(osg::Texture::WRAP_S, osg::Texture::CLAMP_TO_EDGE);
            mTexture->setWrap(osg::Texture::WRAP_T, osg::Texture::CLAMP_TO_EDGE);

            // The image's first row is the top of the screen; the texture coordinates flip it.
            osg::ref_ptr<osg::Geometry> quad = osg::createTexturedQuadGeometry(
                osg::Vec3(-1.f, -1.f, 0.f), osg::Vec3(2.f, 0.f, 0.f), osg::Vec3(0.f, 2.f, 0.f), 0.f, 1.f, 1.f, 0.f);
            quad->setCullingActive(false);
            quad->setUseDisplayList(false);
            // Hidden until the bottom screen has something to show. The camera itself stays
            // visible: a node mask of 0 there would also stop its update callback.
            quad->setNodeMask(0);
            mQuad = quad;
            osg::StateSet* ss = quad->getOrCreateStateSet();
            ss->setTextureAttributeAndModes(0, mTexture, osg::StateAttribute::ON);
            osg::ref_ptr<osg::Program> program = new osg::Program;
            program->addShader(new osg::Shader(osg::Shader::VERTEX, kVert));
            program->addShader(new osg::Shader(osg::Shader::FRAGMENT, kFrag));
            ss->setAttributeAndModes(program, osg::StateAttribute::ON | osg::StateAttribute::OVERRIDE);
            ss->addUniform(new osg::Uniform("panels", 0));
            ss->setAttributeAndModes(new osg::BlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA), osg::StateAttribute::ON);
            ss->setMode(GL_BLEND, osg::StateAttribute::ON);
            ss->setMode(GL_DEPTH_TEST, osg::StateAttribute::OFF);
            ss->setMode(GL_CULL_FACE, osg::StateAttribute::OFF);
            ss->setMode(GL_LIGHTING, osg::StateAttribute::OFF);
            ss->setRenderBinDetails(1000, "RenderBin");
            mCamera->addChild(quad);

            struct Update : osg::NodeCallback
            {
                void operator()(osg::Node* node, osg::NodeVisitor* nv) override
                {
                    Top::get().update();
                    traverse(node, nv);
                }
            };
            mCamera->setUpdateCallback(new Update);
            guiRoot->addChild(mCamera);
            SDL_SetEventFilter(&Top::eventFilter, nullptr);
            Log(Debug::Info) << "OpenMW-DS: top-screen panels ready";
        }

    private:
        // Main thread (update traversal), every frame.
        void update()
        {
            const osg::Viewport* vp = mViewer ? mViewer->getCamera()->getViewport() : nullptr;
            if (vp == nullptr)
                return;
            const int w = static_cast<int>(vp->width());
            const int h = static_cast<int>(vp->height());
            if (w <= 0 || h <= 0)
                return;
            if (w != mWidth || h != mHeight)
                resize(w, h);
            if (mHeader == nullptr)
                return;

            const uint32_t flags = __atomic_load_n(&mHeader->flags, __ATOMIC_ACQUIRE);
            const bool visible = (flags & Visible) != 0;
            {
                std::lock_guard lock(mStateMutex);
                mTakesTaps = visible && (flags & TakesTaps) != 0;
            }
            mQuad->setNodeMask(visible ? ~0u : 0u);
            if (!visible)
                return;
            const uint32_t seq = __atomic_load_n(&mHeader->seq, __ATOMIC_ACQUIRE);
            if (seq == mSeq)
                return;
            const size_t bytes = static_cast<size_t>(mWidth) * mHeight * 4;
            std::memcpy(mImage->data(), mPixels, bytes);
            // A frame finished while copying would leave a mix of two; copy again next frame.
            mSeq = (__atomic_load_n(&mHeader->seq, __ATOMIC_ACQUIRE) == seq) ? seq : seq - 1;
            mImage->dirty();
        }

        void resize(int w, int h)
        {
            std::lock_guard lock(mStateMutex);
            if (mHeader != nullptr)
            {
                munmap(mHeader, mMapSize);
                mHeader = nullptr;
                mPixels = nullptr;
                unlink(mPath.c_str());
            }
            mWidth = w;
            mHeight = h;
            mSeq = 0;
            mCamera->setViewport(0, 0, w, h);
            mImage->allocateImage(w, h, 1, GL_BGRA, GL_UNSIGNED_BYTE);
            mImage->setInternalTextureFormat(GL_RGBA8);
            std::memset(mImage->data(), 0, static_cast<size_t>(w) * h * 4);
            mTexture->setImage(mImage);

            const char* rt = std::getenv("XDG_RUNTIME_DIR");
            const std::string dir = (rt && *rt) ? rt : "/dev/shm";
            mPath = dir + "/openmw-ds-top-" + std::to_string(getpid()) + "-" + std::to_string(++mGeneration);
            mMapSize = kHeaderSize + static_cast<size_t>(w) * h * 4;
            const int fd = open(mPath.c_str(), O_RDWR | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
            if (fd < 0 || ftruncate(fd, static_cast<off_t>(mMapSize)) != 0)
            {
                Log(Debug::Error) << "OpenMW-DS: cannot create " << mPath << ": " << std::strerror(errno);
                if (fd >= 0)
                    close(fd);
                return;
            }
            void* p = mmap(nullptr, mMapSize, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
            close(fd);
            if (p == MAP_FAILED)
            {
                Log(Debug::Error) << "OpenMW-DS: cannot map " << mPath;
                return;
            }
            mHeader = static_cast<Header*>(p);
            std::memcpy(mHeader->magic, "OMWDSTOP", 8);
            mHeader->version = kVersion;
            mHeader->width = static_cast<uint32_t>(w);
            mHeader->height = static_cast<uint32_t>(h);
            mHeader->stride = static_cast<uint32_t>(w) * 4;
            mHeader->seq = 0;
            mHeader->flags = 0;
            mPixels = static_cast<uint8_t*>(p) + kHeaderSize;
            static bool cleanupRegistered = false;
            if (!cleanupRegistered)
            {
                cleanupRegistered = true;
                std::atexit([] { unlink(Top::get().mPath.c_str()); });
            }

            std::vector<uint8_t> payload;
            auto u32 = [&](uint32_t v) {
                for (int i = 0; i < 4; ++i)
                    payload.push_back(static_cast<uint8_t>(v >> (8 * i)));
            };
            u32(static_cast<uint32_t>(mPath.size()));
            payload.insert(payload.end(), mPath.begin(), mPath.end());
            u32(static_cast<uint32_t>(w));
            u32(static_cast<uint32_t>(h));
            u32(static_cast<uint32_t>(kHeaderSize));
            OpenMWDS::sendFrame('W', payload, true);
            Log(Debug::Info) << "OpenMW-DS: top-screen panels " << w << "x" << h << " in " << mPath;
        }

        void sendTouch(uint8_t action, float x, float y)
        {
            std::vector<uint8_t> payload{ action };
            auto f32 = [&](float f) {
                uint32_t v;
                std::memcpy(&v, &f, 4);
                for (int i = 0; i < 4; ++i)
                    payload.push_back(static_cast<uint8_t>(v >> (8 * i)));
            };
            f32(x);
            f32(y);
            OpenMWDS::sendFrame('t', payload, false);
        }

        // Is there a panel under this pixel? Uses the copy the game is showing.
        bool opaqueAt(int x, int y)
        {
            if (x < 0 || y < 0 || x >= mWidth || y >= mHeight || mImage->data() == nullptr)
                return false;
            return mImage->data()[(static_cast<size_t>(y) * mWidth + x) * 4 + 3] > 8;
        }

        // SDL calls this as events are queued (the main thread for input; my own key events come
        // from the link thread and are let through untouched). Returning 0 drops the event.
        static int eventFilter(void*, SDL_Event* e)
        {
            Top& t = get();
            switch (e->type)
            {
                case SDL_MOUSEBUTTONDOWN:
                case SDL_MOUSEBUTTONUP:
                case SDL_MOUSEMOTION:
                    break;
                case SDL_FINGERDOWN:
                case SDL_FINGERUP:
                case SDL_FINGERMOTION:
                    // SDL also sends these touches as mouse events, handled above.
                    return t.mCaptured ? 0 : 1;
                default:
                    return 1;
            }
            std::lock_guard lock(t.mStateMutex);
            if (t.mWidth <= 0)
                return 1;
            const Uint32 windowId = e->type == SDL_MOUSEMOTION ? e->motion.windowID : e->button.windowID;
            int ww = t.mWidth, wh = t.mHeight;
            if (SDL_Window* win = SDL_GetWindowFromID(windowId))
                SDL_GetWindowSize(win, &ww, &wh);
            const int mx = e->type == SDL_MOUSEMOTION ? e->motion.x : e->button.x;
            const int my = e->type == SDL_MOUSEMOTION ? e->motion.y : e->button.y;
            const float x = ww > 0 ? mx * static_cast<float>(t.mWidth) / ww : mx;
            const float y = wh > 0 ? my * static_cast<float>(t.mHeight) / wh : my;

            if (e->type == SDL_MOUSEBUTTONDOWN && e->button.button == SDL_BUTTON_LEFT)
            {
                if (t.mTakesTaps && t.opaqueAt(static_cast<int>(x), static_cast<int>(y)))
                {
                    t.mCaptured = true;
                    t.sendTouch(0, x, y);
                    return 0;
                }
                return 1;
            }
            if (!t.mCaptured)
                return 1;
            if (e->type == SDL_MOUSEMOTION)
            {
                t.sendTouch(1, x, y);
                return 0;
            }
            if (e->type == SDL_MOUSEBUTTONUP && e->button.button == SDL_BUTTON_LEFT)
            {
                t.mCaptured = false;
                t.sendTouch(2, x, y);
            }
            return 0;
        }

        osgViewer::Viewer* mViewer = nullptr;
        osg::ref_ptr<osg::Camera> mCamera;
        osg::ref_ptr<osg::Node> mQuad;
        osg::ref_ptr<osg::Image> mImage;
        osg::ref_ptr<osg::Texture2D> mTexture;
        std::mutex mStateMutex; // between the frame update and the event filter
        int mWidth = 0;
        int mHeight = 0;
        bool mTakesTaps = false;
        bool mCaptured = false;
        uint32_t mSeq = 0;
        int mGeneration = 0;
        std::string mPath;
        size_t mMapSize = 0;
        Header* mHeader = nullptr;
        uint8_t* mPixels = nullptr;
    };
}

extern "C" void companionLinuxAttachTop(osg::Group* guiRoot, osgViewer::Viewer* viewer)
{
    if (const char* off = std::getenv("OPENMW_DS_TOP"); off && std::string(off) == "0")
    {
        Log(Debug::Info) << "OpenMW-DS: top-screen panels off (OPENMW_DS_TOP=0)";
        return;
    }
    Top::get().attach(guiRoot, viewer);
}
