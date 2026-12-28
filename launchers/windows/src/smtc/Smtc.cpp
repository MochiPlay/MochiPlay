#define NOMINMAX
#include <windows.h>
#include <roapi.h>
#include <systemmediatransportcontrolsinterop.h>
#include <shlwapi.h>
#include <shcore.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Media.h>
#include <winrt/Windows.Storage.Streams.h>
#include <memory>

using namespace winrt;
using namespace winrt::Windows::Media;
using namespace winrt::Windows::Storage::Streams;
using namespace std::chrono;

namespace {
// The SDL thread may already be in an apartment. Balance only our own successful initialization.
struct Apartment {
    HRESULT result = RoInitialize(RO_INIT_SINGLETHREADED);
    Apartment() {
        if (result != RPC_E_CHANGED_MODE) check_hresult(result);
    }
    ~Apartment() { if (SUCCEEDED(result)) RoUninitialize(); }
};

struct Session {
    Apartment apartment;
    SystemMediaTransportControls controls{nullptr};
    SystemMediaTransportControls::ButtonPressed_revoker buttons;
    SystemMediaTransportControls::PlaybackPositionChangeRequested_revoker seek;
    HWND window;
    UINT message;
    bool seekable = false;

    Session(HWND hwnd, UINT eventMessage) : window(hwnd), message(eventMessage) {
        auto factory = get_activation_factory<SystemMediaTransportControls, ISystemMediaTransportControlsInterop>();
        check_hresult(factory->GetForWindow(window, guid_of<ISystemMediaTransportControls>(), put_abi(controls)));
        // WinRT can call from another thread. Never capture a Session or Kotlin pointer in a handler.
        buttons = controls.ButtonPressed(auto_revoke, [window = hwnd, message = eventMessage](auto const&, auto const& args) {
            WPARAM command;
            switch (args.Button()) {
                case SystemMediaTransportControlsButton::Play: command = APPCOMMAND_MEDIA_PLAY; break;
                case SystemMediaTransportControlsButton::Pause: command = APPCOMMAND_MEDIA_PAUSE; break;
                case SystemMediaTransportControlsButton::Stop: command = APPCOMMAND_MEDIA_STOP; break;
                case SystemMediaTransportControlsButton::Next: command = APPCOMMAND_MEDIA_NEXTTRACK; break;
                case SystemMediaTransportControlsButton::Previous: command = APPCOMMAND_MEDIA_PREVIOUSTRACK; break;
                default: return;
            }
            PostMessageW(window, message, command, 0);
        });
        controls.IsPlayEnabled(true);
        controls.IsPauseEnabled(true);
        controls.IsStopEnabled(true);
        controls.IsEnabled(true);
    }

    // Windows advertises position control whenever a handler is registered, even on a zero-length timeline.
    void setSeekable(bool enabled) {
        if (seekable == enabled) return;
        if (enabled) {
            seek = controls.PlaybackPositionChangeRequested(auto_revoke, [hwnd = window, id = message](auto const&, auto const& args) {
                PostMessageW(hwnd, id, 0, duration_cast<milliseconds>(args.RequestedPlaybackPosition()).count());
            });
        } else {
            seek.revoke();
        }
        seekable = enabled;
    }
};

RandomAccessStreamReference thumbnail(const wchar_t* cover) {
    if (UrlIsW(cover, URLIS_URL)) {
        return RandomAccessStreamReference::CreateFromUri(winrt::Windows::Foundation::Uri(cover));
    }
    // Local imports store an absolute path. Supply a stream rather than a sandboxed file URI.
    com_ptr<IStream> file;
    check_hresult(SHCreateStreamOnFileEx(cover, STGM_READ | STGM_SHARE_DENY_NONE, 0, FALSE, nullptr, file.put()));
    IRandomAccessStream stream{nullptr};
    check_hresult(CreateRandomAccessStreamOverStream(file.get(), BSOS_DEFAULT, guid_of<IRandomAccessStream>(), put_abi(stream)));
    return RandomAccessStreamReference::CreateFromStream(stream);
}
} // namespace

extern "C" __declspec(dllexport) Session* smtc_open(HWND window, UINT message) noexcept try {
    return new Session(window, message);
} catch (...) {
    OutputDebugStringW(L"MochiPlay: cannot initialize SMTC\n");
    return nullptr;
}

extern "C" __declspec(dllexport) HRESULT smtc_track(Session* session, const wchar_t* title, const wchar_t* artist,
        const wchar_t* album, const wchar_t* cover, int canSkip) noexcept try {
    auto& controls = session->controls;
    controls.IsNextEnabled(canSkip != 0);
    controls.IsPreviousEnabled(canSkip != 0);
    auto display = controls.DisplayUpdater();
    display.ClearAll();
    display.Type(MediaPlaybackType::Music);
    auto music = display.MusicProperties();
    music.Title(title);
    music.Artist(artist);
    music.AlbumTitle(album);
    if (cover && *cover) {
        try { display.Thumbnail(thumbnail(cover)); }
        catch (hresult_error const&) { OutputDebugStringW(L"MochiPlay: SMTC artwork unavailable\n"); }
    }
    display.Update();
    return S_OK;
} catch (...) { return to_hresult(); }

extern "C" __declspec(dllexport) HRESULT smtc_update(Session* session, int status, int64_t positionMs,
        int64_t durationMs, double rate) noexcept try {
    auto& controls = session->controls;
    session->setSeekable(durationMs > 0);
    controls.PlaybackStatus(static_cast<MediaPlaybackStatus>(status));
    controls.PlaybackRate(rate);
    SystemMediaTransportControlsTimelineProperties timeline;
    timeline.StartTime(milliseconds(0));
    timeline.MinSeekTime(milliseconds(0));
    timeline.Position(milliseconds(positionMs));
    timeline.MaxSeekTime(milliseconds(durationMs));
    timeline.EndTime(milliseconds(durationMs));
    controls.UpdateTimelineProperties(timeline);
    return S_OK;
} catch (...) { return to_hresult(); }

extern "C" __declspec(dllexport) void smtc_close(Session* session) noexcept {
    std::unique_ptr<Session> owner(session);
    session->buttons.revoke();
    session->seek.revoke();
    try {
        session->controls.IsEnabled(false);
        session->controls.PlaybackStatus(MediaPlaybackStatus::Closed);
        auto display = session->controls.DisplayUpdater();
        display.ClearAll();
        display.Update();
    } catch (...) { OutputDebugStringW(L"MochiPlay: SMTC window already closed\n"); }
}
