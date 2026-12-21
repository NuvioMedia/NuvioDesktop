#include "mpv_buffer_limits.h"
#include <cassert>
#include <map>
#include <iostream>

int main() {
    using Budget = WindowsBufferMemoryBudget;
    using Limits = WindowsMpvBufferLimits;
    constexpr auto MB = Budget::MB;
    constexpr auto MiB = Budget::MiB;
    constexpr Budget typical{16000 * MB, 10000 * MB};
    std::map<std::string,std::string> stock;
    Limits::applyStock([&](auto k, auto v) { stock[k] = v; });
    assert(stock.size() == 2);
    assert(stock.at("demuxer-max-bytes") == "150MiB");
    assert(stock.at("demuxer-max-back-bytes") == "50MiB");
    constexpr Budget pressure{16000 * MB, 500 * MB};
    assert(Limits::fromBytes(Limits::defaultForward, Limits::defaultBack, 0, 0, false)
        .resolvedForwardBytes(pressure) == 16 * MB);
    assert(Limits::fromBytes(Limits::defaultForward, Limits::defaultBack, 0, 0, true)
        .resolvedForwardBytes(typical) == 2000 * MB);
    assert(typical.recommended(50 * MB) == 2000 * MB);
    assert((Budget{48000 * MB, 30000 * MB}.recommended(50 * MB) == 6000 * MB));
    assert((Budget{16000 * MB, 500 * MB}.recommended(50 * MB) == 0));
    assert((Budget{16000 * MB, 500 * MB}.pressureFallback() == 16 * MB));
    assert((Budget{0, 0}.pressureFallback() == MB));
    assert(Limits::bounded(1024,50).resolvedForwardBytes(typical) == 1024 * MiB);
    assert(Limits::fromBytes(2025 * MB,25 * MB,1200,1200,false).resolvedForwardBytes(typical) == 2000 * MB);
    const auto exact = Limits::fromBytes(1975 * MB,25 * MB,1200,1200,false);
    std::map<std::string,std::string> opts;
    assert(exact.apply([&](auto k, auto v) { opts[k]=v;return 0; },typical));
    assert(opts.at("cache-secs") == "1200" && opts.at("cache-pause-wait") == "1200");
    assert(opts.at("demuxer-max-bytes") == "1975000000" && opts.at("demuxer-max-back-bytes") == "25000000");
    assert(opts.at("cache-pause-initial") == "no");
    assert(Limits::fromBytes(25 * MB,0,95,1200,true).minAheadSeconds == 95);
    assert(Limits::fromBytes(25 * MB,0,0,1200,true).minAheadSeconds == 1200);
    WindowsRebufferGuard g;
    assert(g.update(1000,true,false,false,8.0,2.0,1200) == -1);
    assert(g.update(10999,true,false,false,8.0,2.0,1200) == -1);
    assert(g.update(11000,true,false,false,8.0,2.0,1200) == 1);
    g.applied(1);
    assert(g.update(11200,true,false,false,8.0,2.0,1200) == -1);
    assert(g.update(11300,false,false,false,8.0,2.0,1200) == -1);
    assert(g.update(11800,false,false,false,8.4,2.0,1200) == 1200);
    g.applied(1200);
    for (unsigned i=0;i<30;i++) assert(g.update(20000+i*1000,true,false,false,8.4,i+2.0,1200)==-1);
    assert(g.update(50000,true,false,false,8.4,35.0,1200)==1);
    g.applied(1);
    assert(g.update(50100,false,false,true,9.0,0.0,1200)==-1);
    WindowsRebufferGuard paused;
    assert(paused.update(100,true,false,false,5.0,2.0,600)==-1);
    assert(paused.update(9999,true,true,false,5.0,2.0,600)==-1);
    assert(paused.update(20000,true,false,false,5.0,2.0,600)==-1);
    assert(paused.update(30000,true,false,false,5.0,2.0,600)==1);
    std::cout << "R5_NATIVE_POLICY_AND_WATCHDOG_PASS\n";
}
