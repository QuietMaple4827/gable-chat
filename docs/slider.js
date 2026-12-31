// Brings the middle screenshot forward and dims its neighbours.
(function () {
  var row = document.querySelector('.gallery'), all = row.querySelectorAll('figure'), now = 0;
  function mark() {
    var middle = row.scrollLeft + row.clientWidth / 2, best = 1e9;
    all.forEach(function (f, i) {
      var far = Math.abs(f.offsetLeft + f.offsetWidth / 2 - middle);
      if (far < best) { best = far; now = i; }
    });
    all.forEach(function (f, i) { f.classList.toggle('side', i !== now); });
  }
  function go(i) {
    var f = all[Math.max(0, Math.min(all.length - 1, i))];
    row.scrollTo({ left: f.offsetLeft + f.offsetWidth / 2 - row.clientWidth / 2, behavior: 'smooth' });
  }
  document.querySelector('.prev').onclick = function () { go(now - 1); };
  document.querySelector('.next').onclick = function () { go(now + 1); };
  all.forEach(function (f, i) { f.onclick = function () { go(i); }; });
  row.addEventListener('scroll', mark, { passive: true });
  window.addEventListener('resize', mark);
  mark();
})();
