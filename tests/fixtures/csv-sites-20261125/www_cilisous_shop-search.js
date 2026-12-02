$(function() {

	$(document).on('click', '#sux', function(e) {

		var vv = $('#key').val();
		if (vv == "")
			vv = "电影"
		var enstr = encryptByDES_ModelCBC(vv, "12345678", "12345678");

		window.open("/list.html?ie=utf-8&key=" + enstr + "", '_blank');
	});

	$('#key').on('keypress', function(event) {
		if (event.keyCode == "13") {
			var vv = $('#key').val();
			var enstr = encryptByDES_ModelCBC(vv, "12345678", "12345678");
			window.open("/list.html?ie=utf-8&key=" + enstr + "", '_blank');
		}
	});

	//绑定广告
	setKeyWords();
	setHomeAds();
})


//function afterClick() {

//    var enstr = encryptByDES(vv, "12345678");
//    alert(enstr);
//    window.open("/list?ie=utf-8&key=" + enstr + "", '_blank');
//}



//des
//DES 解密 加密
function encryptByDES_ModelCBC(message, key, iv) {
	var keyHex = CryptoJS.enc.Utf8.parse(key);
	var ivHex = CryptoJS.enc.Utf8.parse(iv);
	encrypted = CryptoJS.DES.encrypt(message, keyHex, {
		iv: ivHex,
		mode: CryptoJS.mode.CBC,
		padding: CryptoJS.pad.Pkcs7
	}
	);
	//默认返回
	var hexStr = encrypted.ciphertext.toString().toUpperCase();
	console.log('加密后的数据:' + hexStr);

	//转64
	var oldHexStr = CryptoJS.enc.Hex.parse(hexStr);
	console.log(oldHexStr);
	var base64Str = CryptoJS.enc.Base64.stringify(oldHexStr);
	console.log('转为Base64的字符串:' + base64Str);


	return base64Str;
}
//DES 解密

function decryptByDES(ciphertext, key) {
	var keyHex = CryptoJS.enc.Utf8.parse(key);
	// direct decrypt ciphertext
	var decrypted = CryptoJS.DES.decrypt({
		ciphertext: CryptoJS.enc.Base64.parse(ciphertext)
	}, keyHex, {
		mode: CryptoJS.mode.ECB,
		padding: CryptoJS.pad.Pkcs7
	});
	return decrypted.toString(CryptoJS.enc.Utf8);
}

//获取广告事件
function setKeyWords() {
	var home_hotkeys = $("#home_hotkeys").val();
	$.ajax({
		//url: "https://dht.jbib.com/advert/advert/hotkeys",
		url: "/api/hotkeys",
		type: 'post',
		dataType: 'json',
		async: true,
		cache: false,
		//data: { domain: domain },
		success: function(data) {
			// 1) 先逐层判空，避免 data / data.data 为 null 时报错
			if (!data || !data.data || !data.data.elementData) {
			    return; // 没有热词数据，直接返回，不再往下渲染
			}
			// 2) 确认 elementData 确实是数组再遍历
			var jsonMsg = data.data.elementData;
			if (!Array.isArray(jsonMsg) || jsonMsg.length === 0) {
			    return;
			}
			var k_html = "";
			//var ad_html = "";
			$.each(jsonMsg, function(index, obj) {
				if (obj != null) {
					if (obj.isad == 0) {

						//k_html += "<li><a href=" + obj.url + ">" + obj.keyword + "</a></li>";
					}
					else {
						//ad_html += "<li><a href=" + obj.url + " target=\"_blank\"><font color=\"red\">" + obj.keyword + "</font></a></li>";
						k_html += "<li><a target=\"_blank\" href=http://" + obj.url + ">" + obj.keyword + "</a></li>";
					}
				}
			});
			$("#k_html").append(k_html);
			//$("#ad_html").append(ad_html);
			/*for (var i = 0; i < jsonMsg.length; i++) {
				var jsonData = JSON.parse(jsonMsg);
				alert(jsonData);
				var v_keyword = jsonData.data[i].keyword;
				alert(v_keyword);
			}
		    
		  
			$('#name_IK').text(name_IK);
			$('#name_IK_1').text(name_IK);
			$(document).attr("title", name_IK);*/
		},
		error: function(data) {
			//alert("error_ax");
		}
	});
}


function setHomeAds() {
	var domain = $('#domain').val();
	var ads = $("#home_ads").val();
	$.ajax({
		//url: "https://dht.jbib.com/advert/advert/ads",
		url: '/api/adapi',
		type: 'post',
		dataType: 'json',
		async: true,
		cache: false,
		data: { domain: domain, controller: 0, device: 0 },
		success: function(data) {
			var jsonMsg = data.data.infos;
			if (jsonMsg != null) {
				var ad_html = "";
				$.each(jsonMsg, function(index, obj) {
					//alert(obj.elementData);
					if (obj != null) {

						if (obj.model == 'DCPC' && obj.billboardBcode == 'H001') {
							// ad_html += "<li><a href=" + obj.unionUrl + " target=\"_blank\"><font color=\"red\">" + obj.adname + "</font></a></li>";
							ad_html += "<a href=" + obj.unionUrl + " target=\"_blank\" class=\"c - gap - top - xsmall item_3WKCf\"><span class=\"s2\"><font color=\"red\">" + obj.adname + "</font></span></a>";
						}
					}
				});

				$("#ad_html").append(ad_html);
				/*for (var i = 0; i < jsonMsg.length; i++) {
					var jsonData = JSON.parse(jsonMsg);
					alert(jsonData);
					var v_keyword = jsonData.data[i].keyword;
					alert(v_keyword);
				}
			    
			  
				$('#name_IK').text(name_IK);
				$('#name_IK_1').text(name_IK);
				$(document).attr("title", name_IK);*/
			}

		},
		error: function(data) {
			// alert("error_b");
		}
	});
}